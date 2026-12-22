EventList {
	classvar <all, current, <>playFn, <>cursor;
	// §9b: the most recent list-play epoch, snapshotted by MIDIItem.record into the
	// take so source-preferred addItem aligns to the playthrough the overdub actually
	// heard — not this list's lastPlayEpoch, which any later replay would clobber.
	classvar <currentPlayEpoch;
	classvar legacyWarned; // follow keys already warned about (followSource)
	// Function-valued callbacks and clock inputs are not lazy event values.
	classvar <>lazyExclude;
	// Session-wide solo/mute (EventList.solo_/mute_), applied to EVERY list on top of
	// its own: a voice plays only if it passes both, so mutes OR and solos AND.
	classvar globalSolo, globalMute;
	// A list's env is offered to nested children as an outer environment
	// (prEnvOuter); these keys are *sequenced's own bookkeeping, and \section in
	// particular would shadow a real musical key.
	classvar <>envExclude;
	var <events, <preview, <>defaultType, <routes, <>addFunc, <>previewPrep;
	var <>env, <>context;
	var <>autoExpand = false;
	var <>batchWindow = 0.05, batchEndTime = -1e9, batchFirstWhen = 0, batchTempoEnv,
		batchMonoStates;
	var <name, <>voiceSpace;
	var <solo, <mute;
	/* tempoMap is getter-only: the setter (tempoMap_) converts and normalizes
	   whatever it is given and drops the beat->wall cache. t0 is the seconds
	   offset the normalization removed (the absolute recorded time of the map's
	   first anchor), read only for recorded-take placement. */
	var <>beatDur, <tempoMap, <t0 = 0;
	// §10 prepare/fire: leadTime = prepare budget; first sound lands at exactly
	// leadTime + latency after play (deterministic — see prPlayPrepared; nil =
	// adaptive ASAP start). prPlayGen = generation counter letting stop/replay
	// cancel already-scheduled sends.
	var <>leadTime, <lastPlayEpoch;
	var prPlayGen = 0, prActiveMonos;
	// Memoized beat->wall integral (see beatToWall): cumulative wall-seconds at each
	// tempoEnv segment boundary, built once per tempoEnv so completed segments aren't
	// re-integrated for every event. Keyed on tempoEnv identity.
	var prWallEnv, prWallStarts, prWallCum, prWallLevels, prWallTimes, prWallCurves;
	// Base-wall integral (prBaseWallAt) at each prWallStarts boundary, cached so a warm
	// beatToWall pays ONE tempoMap.timeAt (the partial's endpoint), not two.
	var prWallBase;
	// Per-segment cumulative sub-grids for ramp segments over a tempoMap base
	// (nil for step/flat-base segments) — see prBuildRampSub.
	var prWallSubs;

	*initClass {
		all = ();
		lazyExclude = IdentitySet[
			// callbacks invoked by the play path
			\extra, \send, \func, \action, \callback, \finish, \filterFunc, \play,
			\filter,
			// inputs used to build the lazy-value clock context, and the clock
			// functions clockPattern puts ON the event (resolving them would call
			// them with no args and replace each with a single number)
			\tempoTrack, \when, \secsFor, \beatsFor,
			// a Function here is a source-map function, evaluated by the resolver
			// (AudioItem.prResolveSourceMap / prEmitMi2Follow) with the take's
			// sources in scope — never as a plain lazy value
			\sourceTempoMap, \followTrack,
			// a UGen graph function ({ |in| ... }) the play path wraps in an Effect
			\effect
		];
		envExclude = IdentitySet[\nextWhen, \cursor, \section];
		Class.initClassTree(Event);
		// Run functions through the normal schedule and expose the event both as
		// currentEnvironment and as the argument.
		Event.addEventType(\func, { ~func.value(currentEnvironment) });
        Event.addEventType(\eventList, {
            var list = ~eventList.isKindOf(EventList).if{
                ~eventList
            }{
                EventList(~eventList)
            };
            var range = EventList.listRange(currentEnvironment);
            list.play(range[0], to: range[1],
                ctx: EventList.prNestCtx(currentEnvironment, nil, nil))});
	}

	/* Looking a list up NEVER makes it current — see the `current` instance method.
	   *new used to do it as a side effect, so `EventList(\verse)` read anywhere
	   (an argument list, say) silently redirected every following \symbol.add. */
	*new { |name, defaultType|
		var instance;
		name.notNil.if {
			all[name].notNil.if {
				defaultType !? { all[name].defaultType_(defaultType) };
				^all[name]
			}
		};
		instance = super.new.init(defaultType, name);
		name !? { all[name] = instance };
		^instance
	}

	/* A list nobody looks up by name (a nested part built inline). It gets a
	   private voice namespace (voiceKey) but is not put in `all`, so
	   EventList(\x), *load and Origin never see it, and repeated sends don't
	   pile up registry entries.
	     eventList: EventList.anon.use { |e| e.addItem(0, ...) } */
	*anon { |defaultType|
		^super.new.init(defaultType, ("anon" ++ UniqueID.next).asSymbol)
	}

	*at { |name| ^all[name] }

	/* Build lists from their org blocks unless already built:
	     EventList.load(\groove).tempoMap
	     EventList.load([\BflatFsharp, \groove], force: true)
	   Each name runs its #+NAME: EventList:name block (Block.sc) when the list is
	   missing or empty, when the block's text changed since it last ran, or with
	   force: true. A name with no block and no built list warns, suggesting the
	   closest #+NAME:. Nothing is freed afterwards, so a caller's play right
	   after load is not cut. Answers the EventList, or an Array of them for an Array
	   of names. Prefer EventList.block(\name) for one list. */
	*load { |names, force = false|
		var single = names.isKindOf(Symbol);
		var lists = names.asArray.collect { |n|
			var el = all[n], needs = force or: { el.isNil } or: { el.events.isEmpty };
			var b = Block(this.blockName(n));
			case
			{ b.locate(false) } {
				/* a list built by a ,. send (never run through Block) is current;
				   after a Block run, a changed text reruns it */
				(needs or: { b.ranHash.notNil and: { b.code.hash != b.ranHash } }).if {
					b.run;
					(all[n].isNil or: { all[n].events.isEmpty }).if {
						("EventList.load: % ran but ".format(b) ++ "\\" ++ n ++ " is still empty").warn
					}
				}
			}
			{ needs.not } { }
			/* not built and no block: locate again, warning with a suggestion */
			{ b.locate };
			this.new(n)
		};
		^single.if { lists[0] } { lists }
	}

	/* The list \symbol.add and the EventList class methods write to. Nothing sets
	   it implicitly: say EventList(\verse2, \default).current.clear. Inside a
	   list.use { } block the innermost enclosing list answers first (see `use`). */
	*current {
		^currentEnvironment[\prEventListUse] ?? { current } ?? {
			("EventList: no current list — call .current on one first "
				"(EventList(\\name).current)").warn;
			nil
		}
	}
	*current_ { |list| current = list }

	*kf { |name, voiceSpace|
		^this.new(name, \keyFrame).voiceSpace_(voiceSpace ? VoiceSpace.default)
	}

	/*
	 A list whose sections lay themselves end to end: each new section starts where
	 the previous one ended, so inserting or dropping a section ripples the rest
	 forward at add time (no resequence pass — this only ever looks backward).

	 section opens a new section on every call; a positional Symbol names the child
	 EventList and supplies the default navigation label:
	   e.section(\verse);
	   e.add(eventList: \extraPercussion);  // layer onto this verse
	   e.section(\verse);                  // another verse, not another layer
	   e.section(\verse, section: \verseInD, with: (tonic: \d));
	 play(fromSection:) finds the first occurrence of a label. Anonymous sections
	 (e.g. section(newType: \note, dur: 4)) group layers without a public label.

	 Legacy add(section: ...) still uses \section as the grouping key.
	 Consecutive adds carrying the SAME \section value
	 are LAYERS of one section: they share its start beat. The event that NAMED the
	 section governs its length — layers do not extend it, so a layer that runs
	 longer simply spills into the sections that follow. An add that names no
	 section inherits the open one, so only the first layer has to say where it is —
	   e.add(section: \verse, eventList: \band);
	   e.add(eventList: \extraPercussion);   // layers onto \verse
	 A list that never names a section has none open, so bare adds sequence instead
	 (`e.add(eventList: \verse); e.add(eventList: \chorus)` still lays end to end).
	 Non-consecutive repeats of a value are separate sections, so a form that comes
	 back to \verse later still sequences; `again: true` starts a new section from an
	 add that would otherwise layer — a back-to-back repeat, or a bare add meant to
	 follow the open section rather than join it.

	 The inherited key is used for grouping only: it is never written onto the event,
	 so nothing downstream sees a \section it did not ask for.

	 sectionDur answers "how many beats does this event occupy": a number makes the
	 event a section (or a layer of one), nil means it does not occupy time and
	 anchors to the current section's start instead (a one-off note, a callback).
	 The default measures nested \eventList events and anything carrying \dur, so
	 `e.add(eventList: \verse)` needs no length; a caller with its own notion of
	 section length (Mandarin's Song sections) passes a function.

	 An add that names a \section EXPLICITLY always occupies time: where nothing
	 measures (an sv: take, a bare func, a child list of those — all span 0) it
	 falls back to one beat rather than becoming a point event, so the section
	 opens where it was written instead of collapsing onto the previous one. That
	 beat is a placeholder, not a measurement — pass a \dur wherever the length
	 matters. Applies to a custom sectionDur too, and never to a layer.

	 quantum, when given, rounds MEASURED durations up to a multiple of it — a bar,
	 a phrase, whatever this song counts in; there is no default. An explicit \dur
	 on the event is taken as written.
	*/
	*sequenced { |name, defaultType, sectionDur, quantum|
		var list = this.new(name, defaultType);
		list.clear;
		list.env[\nextWhen] = 0;
		list.env[\cursor] = 0;
		list.env[\section] = nil;
		list.addFunc = { |ev, l|
			var opening = ev.removeAt(\eventListSectionStart) == true;
			/* an add that names no section joins the open one (nil while no
			   section has been named — bare adds then sequence). */
			var key = opening.if {
				ev[\section] ?? { Ref(nil) }
			} { ev[\section] ?? { l.env[\section] } };
			var dur = sectionDur.notNil.if { sectionDur.(ev, l) } {
				/* default: only events that occupy time are sections; a point event
				   (a one-off note, a callback) anchors to the cursor instead. */
				var d = l.prTailOf(ev);
				(d > 0).if { d } { nil }
			};
			var layer = opening.not and: { key.notNil }
				and: { l.env[\section].notNil }
				and: { key == l.env[\section] }
				and: { (ev[\again] ? false) != true };
			/* Naming a \section is a statement that one opens HERE, so it occupies
			   time even when nothing in it measures. An unmeasurable child — a list
			   whose length lives inside a synth, an sv: take, a bare func — spans 0,
			   and without this would fall through to the point-event branch and
			   silently anchor to the PREVIOUS section's start, so play(fromSection:)
			   would start on that one instead. One beat is the smallest length that
			   still opens a section; give the add a real \dur (or the child a \dur
			   on its last event) where the musical length matters. A layer is exempt:
			   it joins an open section and has no say in where that section ends. */
			(dur.isNil and: { opening or: { ev[\section].notNil } }
				and: { layer.not }).if { dur = 1 };
			(dur.notNil and: { quantum.notNil } and: { ev[\dur].isNil }).if {
				dur = dur.roundUp(quantum)
			};
			(dur.isNil or: { layer }).if {
				/* Anchored to the open section's start, any explicit \when being an
				   offset from it: either the event occupies no time at all, or it is
				   another layer of the section — and a layer has no say in where the
				   section ends (the event that named it governs that), so one running
				   longer just spills into what follows.  */
				ev[\when] = (l.env[\cursor] ? 0) + (ev[\when] ? 0)
			} {
				/* a new section. An explicit \when is a gap relative to the previous
				   section's start (the convention the Mandarin list has always used)
				   and, as there, does not itself advance the running end. */
				ev[\when].notNil.if {
					var prev = l.events.last;
					ev[\when] = (prev !? { prev[\when] } ? 0) + ev[\when];
					/* section() is a sequencing verb, so its gap still advances the
					   running end: what follows lands after this section instead of
					   on top of it. Legacy add(section:, when:) keeps the Mandarin
					   convention of a gap that does not advance. */
					opening.if { l.env[\nextWhen] = ev[\when] + dur }
				} {
					ev[\when] = l.env[\nextWhen] ? 0;
					l.env[\nextWhen] = ev[\when] + dur
				};
				l.env[\cursor] = ev[\when];
				l.env[\section] = key
			}
		};
		^list
	}

	/* Open a section independently of its navigation label. Positional arguments
	   follow add's convention: a leading Number is the \when gap, and the child
	   (Symbol or EventList) may take its place or follow it —
	   section(\myList), section(4, \myList, dur: 8), section(4, dur: 8).
	   Normalize to add's Event form so keyword-only calls do not acquire an
	   implicit when: 0. */
	section { |...args, kwargs|
		var event = kwargs.asEvent;
		var when, child;
		env.includesKey(\nextWhen).not.if {
			Error("EventList.section requires an EventList.sequenced list").throw
		};
		(args.size > 2).if {
			Error("EventList.section accepts at most a when and a child").throw
		};
		args[0].isNumber.if { when = args[0]; child = args[1] } {
			(args.size > 1).if {
				Error("EventList.section: a second positional needs a numeric when first").throw
			};
			child = args[0]
		};
		when.notNil.if {
			event.includesKey(\when).if {
				Error("EventList.section: supply when positionally OR as when:").throw
			};
			event[\when] = when
		};
		child.notNil.if {
			(child.isKindOf(Symbol) or: { child.isKindOf(EventList) }).not.if {
				Error("EventList.section: child must be a Symbol or EventList").throw
			};
			event.includesKey(\eventList).if {
				Error("EventList.section: supply the child positionally OR as eventList:").throw
			};
			event[\eventList] = child
		};
		child = event[\eventList];
		event[\section].isNil.if {
			child.isKindOf(Symbol).if { event[\section] = child };
			child.isKindOf(EventList).if { event[\section] = child.name };
		};
		event[\eventListSectionStart] = true;
		^this.add(event)
	}

	*newFrom { |other, name, newVoiceSpace=false|
		var src = other.isKindOf(Symbol).if { all[other] } { other };
		var instance;
		src.isNil.if { Error("EventList.newFrom: no list named %".format(other)).throw };
		instance = this.new(name, src.defaultType);
		^instance.copyFrom(src, newVoiceSpace)
	}

	copy { |newVoiceSpace=false|
		var instance = this.class.new(nil, defaultType);
		^instance.copyFrom(this, newVoiceSpace)
	}

	copyFrom { |other, newVoiceSpace=false|
		events      = other.events.copy;
		context     = other.context.copy;
		routes      = other.routes.copy;
		env         = other.env.copy;
		addFunc     = other.addFunc;
		previewPrep = other.previewPrep;
		autoExpand  = other.autoExpand;
		batchWindow = other.batchWindow;
		// tempo + mix state travel with the copy — without these a copied (or nested)
		// list plays flat at 1 s/beat and forgets its solo/mute scoping (§5).
		beatDur     = other.beatDur;
		tempoMap    = other.tempoMap;
		t0          = this.prListT0(other) ? 0;
		solo        = other.solo.copy;
		mute        = other.mute.copy;
		voiceSpace  = newVoiceSpace.if { VoiceSpace.new } { other.voiceSpace };
		^this
	}

	// class-level forwarding for common methods
	// SC cannot forward kwargs directly; normalize them into one event.
	*add { |...args, kwargs|
		var when = args[0];
		args[1].isKindOf(Pattern).if { ^this.current.addPattern(when ? 0, args[1]) };
		when.isKindOf(Event).if { ^this.current.add(when) };
		^this.current.add((when: when ? 0) ++ kwargs.asEvent)
	}
	*addContext { |...args, kwargs|
		var event;
		args[0].isKindOf(Event).if {
			event = args[0]
		} {
			event = (when: args[0] ? 0) ++ kwargs.asEvent
		};
		^this.current.addContext(event)
	}
	// cursor handling lives in the instance play (prApplyCursor)
	*play { |from, fromEvent, fromSection, to, ctx, dur, solo, mute, with|
		^this.current.play(from, fromEvent, fromSection,
			to, ctx, dur, solo, mute, with)
	}
	/* cursor (set by ,ec / ,cu in nvim) is where a play with no start given
	   begins: a Number = beat, a Symbol/String = fromSection:, [section, beats]
	   = that many beats into the section. Explicit from:/fromEvent:/fromSection:
	   win. Answers [from, fromSection]. */
	*prApplyCursor { |from, fromEvent, fromSection|
		var c = cursor;
		(from.isNil and: { fromSection.isNil } and: { fromEvent.isNil }).if {
			case
			{ c.isNumber } { from = c }
			{ c.isKindOf(Symbol) or: { c.isString } } { fromSection = c.asSymbol }
			{ c.isArray and: { c.size == 2 } } { fromSection = c[0].asSymbol; from = c[1] }
		};
		^[from ? 0, fromSection]
	}
	/* Class-level solo/mute is GLOBAL, not a proxy for the current list: it lives
	   on the class, so rebuilding a list (EventList.anon re-run) keeps it. Each list
	   still has its own solo_/mute_ (EventList.current.mute_(...)). An event must
	   pass both levels (see shouldPlay): muted at either level = silent, and with
	   solos at both levels it must match each. nil clears. */
	*solo_ { |val| globalSolo = val.notNil.if { val.asArray.as(Set) } }
	*mute_ { |val| globalMute = val.notNil.if { val.asArray.as(Set) } }
	*solo { ^globalSolo }
	*mute { ^globalMute }
	*clear { ^this.current.clear }
	*clearContext { ^this.current.clearContext }
	*setupContext { ^this.current.setupContext }
	*size { ^this.current.size }
	*do { |func| ^this.current.do(func) }
	*addRoute { |key, type| ^this.current.addRoute(key, type) }
	*preview_ { |val| ^this.current.preview_(val) }
	*preview { ^this.current.preview }
	*addFunc_ { |val| ^this.current.addFunc_(val) }
	*env { ^this.current.env }
	*tempoMap { ^this.current.tempoMap }
	*tempoMap_ { |map| ^this.current.tempoMap_(map) }
	*context { ^this.current.context }
	*context_ { |list| ^this.current.context_(list) }
	*previewPrep { ^this.current.previewPrep }
	*previewPrep_ { |val| ^this.current.previewPrep_(val) }
	*voices { ^this.current.voices }
	*resolvedEvents { ^this.current.resolvedEvents }

	// name is both the registry key and the voice namespace.
	init { |defType, aName|
		events = List[];
		context = List[];
		defaultType = defType;
		name = aName;
		routes = ();
		// Infer \func before applying defaultType.
		routes[\func] = \func;
		env = ();
		batchMonoStates = IdentityDictionary.new;
		prActiveMonos = IdentitySet.new;
	}

	addRoute { |key, type|
		routes[key] = type;
	}

	voiceKey { |v|
		(name.notNil and: { v.notNil }).if {
			^(name.asString ++ "_" ++ v.asString).asSymbol
		};
		^v
	}

	// Resolve a stored event without mutating it.
	resolveEvent { |ev, tempoEnv, outer|
		var hasLazy = this.prHasLazy(ev);
		var hasCallback = this.prHasCallback(ev);
		var res = (name.notNil or: { voiceSpace.notNil } or: { hasCallback }).if { ev.copy } { ev };
		var proto;
		name.notNil.if { res.put(\voice, this.voiceKey(ev[\voice] ? \default)) };
		voiceSpace.notNil.if { proto = (voiceSpace: voiceSpace) };
		// Callbacks run later, so expose their clock context through the event proto.
		hasCallback.if {
			var ctx = this.prTempoContext(ev, tempoEnv ?? { this.prLazyTempoEnv });
			proto = proto ? ();
			// Environment proto entries take precedence; preserve explicit event keys.
			ctx.keysValuesDo { |k, v| res[k].isNil.if { proto[k] = v } };
			// The nesting context's outer bundle sits BEHIND the clock context, so a
			// callback reads ~root from the parent while ~wall still means this event.
			outer !? { outer.keysValuesDo { |k, v|
				(res[k].isNil and: { proto[k].isNil }).if { proto[k] = v } } };
		};
		proto !? { res.proto = proto };
		// Resolve last so lazy values see the namespaced voice.
		hasLazy.if {
			res = this.prResolveLazy(res, tempoEnv ?? { this.prLazyTempoEnv }, outer)
		};
		^res
	}

	// Share one tempoEnv across the sweep to avoid O(n^2) derivation.
	resolvedEvents { |tempoEnv, outer|
		tempoEnv = tempoEnv ?? {
			events.any { |e|
				this.prHasLazy(e) or: { this.prHasCallback(e) }
			}.if { this.prLazyTempoEnv }
		};
		^events.collect { |e| this.resolveEvent(e, tempoEnv, outer) }
	}

	/*
	 Extent in beats: the last beat anything in this list still occupies. The tail
	 is per type — a nested \eventList recurses (trimmed by its own start/end and
	 scaled by its rate), anything carrying \dur occupies that, everything else is
	 a point. `seen` guards cyclic nesting the same way prepare does.

	 This is a floor, not an intent: a section that ends in a rest measures short.
	 Put \dur on the nesting event where the musical end differs from the last note.
	*/
	span { |seen|
		seen = seen ?? { IdentitySet[] };
		seen.includes(this).if { ^0 };
		seen = seen.copy.add(this);
		^events.inject(0) { |acc, ev|
			acc.max((ev[\when] ? 0) + this.prTailOf(ev, seen))
		}
	}

	prTailOf { |ev, seen|
		var child, rate;
		ev[\dur] !? { |d| ^d };
		((ev[\type] == \eventList) or: { ev[\eventList].notNil }).if {
			child = ev[\eventList].isKindOf(EventList).if {
				ev[\eventList]
			} {
				EventList.at(ev[\eventList])
			};
			child.isNil.if {
				"EventList.span: no list named %".format(ev[\eventList]).warn;
				^0
			};
			rate = (ev[\tempo] ? 1) / (ev[\stretch] ? 1);
			^(((EventList.listRange(ev)[1] ?? { child.span(seen) }) - EventList.listRange(ev)[0]) / rate).max(0)
		};
		^0
	}

	// Function-valued event fields resolve at read time against the event's current
	// clock context. getSlice's zero-argument functions remain add-time operations.
	prIsLazy { |key, val, ev|
		^val.isKindOf(Function) and: { EventList.prKeepsFunction(ev, key).not }
	}

	/* A Function under `key` is passed through to the play path, never resolved as
	   a lazy value: lazyExclude, plus an audio item's UGen-source keys
	   (AudioItem.modKeys — rate: { SinOsc.kr(3).range(0.9, 1.1) }). Per event type,
	   so a lazy rate: on any other event still resolves. */
	*prKeepsFunction { |ev, key|
		^lazyExclude.includes(key) or: {
			ev.notNil
			and: { [\audioItem, \audioItemTempoFollow].includes(ev[\type]) }
			and: { AudioItem.modKeys.includes(key) }
		}
	}

	prHasLazy { |ev|
		ev.keysValuesDo { |k, v| this.prIsLazy(k, v, ev).if { ^true } };
		^false
	}

	// Callbacks need their clock context on the event proto (see resolveEvent).
	prHasCallback { |ev|
		ev.keysValuesDo { |k, v|
			(v.isKindOf(Function) and: { EventList.prKeepsFunction(ev, k) }).if { ^true }
		};
		^false
	}

	// Clock context at `when`, including \tempoTrack via beatToWall/wallToBeat.
	prTempoContext { |ev, tempoEnv|
		var when = ev[\when] ? 0;
		var wall = this.beatToWall(when, tempoEnv);
		^(
			list:       this,
			// slice position for callbacks from a multi-`when` add
			x:          ev[\sliceIndex],
			n:          ev[\sliceCount],
			sliceIndex: ev[\sliceIndex],
			sliceCount: ev[\sliceCount],
			tempoMap:   tempoMap,
			tempoEnv:   tempoEnv,
			// wall time and local composed tempo at this event
			wall:       wall,
			secPerBeat: this.beatToWall(when + 1, tempoEnv) - wall,
			// Accept both ~secsFor.(d) and ev.secsFor(d); Event method dispatch inserts
			// the environment as the first argument.
			secsFor: { |a, b|
				var d = a.isKindOf(Environment).if { b ? 1 } { a ? 1 };
				this.beatToWall(when + d, tempoEnv) - wall
			},
			beatsFor: { |a, b|
				var d = a.isKindOf(Environment).if { b ? 1 } { a ? 1 };
				this.wallToBeat(wall + d, tempoEnv) - when
			}
		)
	}

	// Lazy values can read sibling keys; LambdaEnvir detects cycles.
	prResolveLazy { |ev, tempoEnv, outer|
		// proto-free: with a callback present, resolveEvent has already put the clock
		// context and outer on ev's proto, and a proto-aware scratch[k].isNil would
		// then skip those keys — leaving LambdaEnvir (own entries only) without them.
		var scratch = ev.copy.proto_(nil);
		var out = ev.copy;
		// Thunks prevent LambdaEnvir from invoking context values themselves.
		this.prTempoContext(ev, tempoEnv).keysValuesDo { |k, v|
			scratch[k].isNil.if { scratch[k] = { v } }
		};
		// Outer entries go in RAW, not thunked, so a bundle entry behaves exactly
		// like an event key: a Function is lazy (LambdaEnvir calls it in the CHILD's
		// namespace, so `with: (dyn: { ~wall * 0.1 })` resolves per child event
		// against that event's clock), anything else passes through unchanged.
		outer !? { outer.keysValuesDo { |k, v| scratch[k].isNil.if { scratch[k] = v } } };
		{
			var le = LambdaEnvir(scratch);
			le.use {
				ev.keysValuesDo { |k, v|
					this.prIsLazy(k, v, ev).if { out[k] = le.at(k) }
				}
			};
		}.value;
		^out
	}

	// Derive from raw events to avoid recursion through resolvedEvents.
	prLazyTempoEnv {
		^this.tempoEnv(events.select { |e| this.shouldPlay(e) })
	}

	voices {
		var seen = Set[];
		events.do { |e|
			e[\voice] !? { |v| seen.add(this.voiceKey(v)) }
		};
		^seen.asArray
	}

    names {
        ^events.collect(_[\name]).reject(_.isNil).asSet.asArray
    }

	// Copy events of `voice` whose `when` is in [from, to) (nil bound = open),
	// shift each by `offset` beats, and re-insert. `newVoice` retargets the copies;
	// `dropTempoTrack` strips \tempoTrack so the copy doesn't duplicate tempo anchors.
	// `offset` is a pure delta — to land a slice at beat X, use offset = X - from.
	copyVoice { |voice, offset = 0, from, to, newVoice, dropTempoTrack = true|
		var monoRuns = IdentityDictionary.new;
		var copies = events
			.select { |e|
				var w = e[\when] ? 0;
				((e[\voice] ? \default) == voice)
					and: { from.isNil or: { w >= from } }
					and: { to.isNil   or: { w <  to  } }
			}
			.collect { |e|
				var c = e.copy, fresh;
				c[\when] = (c[\when] ? 0) + offset;
				// A copy plays as an independent mono voice. Preserve grouping among
				// the copied events, but never share playback state with the source.
				c[\eventListMonoRun] !? { |old|
					fresh = monoRuns[old];
					fresh.isNil.if {
						fresh = Ref(nil);
						monoRuns[old] = fresh;
					};
					c[\eventListMonoRun] = fresh
				};
				newVoice       !? { c[\voice] = newVoice };
				dropTempoTrack.if { c.removeAt(\tempoTrack) };
				c
			};
		this.prStampSource;
		events.addAll(copies);
		^copies
	}

	// Copy and tag a player's events. Preview the flattened insert as one ordered batch.
	prInsertItemEvents { |player, whenFn, voice, mk|
		var srcName = player.source.tryPerform(\name) !? { |n| n.asString.asSymbol };
		var offsets;
		var added = player.midiEvents.collect { |e|
			var c = e.copy.put(\when, whenFn.(e));
			srcName !? { c[\name] = c[\name] ? srcName };
			c.put(\latency, Server.default.latency);
			voice !? { c[\voice] = voice };
			mk !? { c.put(\mk, mk) };
			c
		};
		(preview.notNil and: { added.isEmpty.not }).if {
			offsets = this.nextPreviewOffset(added.collect { |e| e[\when] });
			added.do { |e, i| this.storeAndPreview(e, offsets[i]) }
		} {
			this.prStampSource;
			events.addAll(added)
		};
		^added
	}

	// default \mk for inserted events: the take's recordedMk, reduced to a light
	// reference (name Symbol) — never a live object. MIDIItem.player doesn't stamp
	// recordedMk onto the player, so fall back to the source item (mirrors
	// MIDIItemPlayer.play's `recordedMk ? source.recordedMk`).
	prItemMk { |player|
		var r = player.tryPerform(\recordedMk)
			?? { player.tryPerform(\source).tryPerform(\recordedMk) };
		^r !? {
			case
			{ r.isKindOf(Event) } { r[\name] }
			{ r.isKindOf(MicroKeys) } { r.name ? r }
			{ r.isKindOf(Symbol) } { r }
		}
	}

	// Insert a MIDI item/player/selection, or an audio Take. at: nil restores its
	// recorded position; a beat places its start, and \original resolves its
	// recorded wall time through the current map. offset nudges the result. align
	// nests instead of flattening; grid controls its entry snap.
	//
	//     e.addItem(AudioItem("tambo-test").take(0), at: 8)
	//
	// An audio Take takes a NUMERIC at: only (prAddAudioItem); mk: and grid: are
	// MIDI-only and ignored for it. Every OTHER keyword goes into the audio event
	// unchanged — addItem only fills when:/item:/take: — so it and a hand-written
	// add((type: \audioItem, followTrack: \eventList, ...)) are one dialect:
	//
	//     e.addItem(Take(\drums, 3), at: 8, sourceTempoMap: \marks, fromBeat: 8)
	addItem { |player, at, voice, mk, offset, align, grid ...args, kwargs|
		var tm, whenFn, ep, sl, env, fromWall, epoch;
		(player.isNumber or: { player == \original }).if { var swap = player; player = at; at = swap };
		player = player.player;
		player.isKindOf(Take).if { ^this.prAddAudioItem(player, at, voice, offset, align, kwargs) };
		(kwargs.notNil and: { kwargs.clump(2).any { |kv| kv[0] == \followTrack } }).if {
			^this.prAddItemMi2(player, at, voice, mk, offset, align, kwargs)
		};
		(kwargs.notNil and: { kwargs.notEmpty }).if {
			"EventList.addItem: % ignored for a MIDI take".format(kwargs.clump(2).collect(_[0])).warn
		};
		align.notNil.if { ^this.prAddItemNested(player, at, voice, mk, offset, align, grid) };
		(at == \original).if {
			at = this.itemStartBeat(player) ?? {
				^"EventList.addItem: at: \\original needs a take with a recordPlayEpoch (recorded against a playing list) — pass a beat instead".warn
			}
		};
		at.notNil.if {
			tm = { player.tempomap }.try;
			whenFn = tm.notNil.if(
				{ { |e| at + tm.prAtExtrapolated(e.timestamp - tm.t0, tm.env) } },
				{ { |e| at + (e.timestamp - (player.start ? 0)) } });
		} {
			// Prefer the epoch snapshotted INTO the take at record time (the playthrough
			// it overdubbed against) so a later replay of this list can't misalign it;
			// fall back to this list's lastPlayEpoch for takes from before this was wired.
			ep = player.tryPerform(\recordPlayEpoch) ? lastPlayEpoch;
			ep.isNil.if {
				^"EventList.addItem: no play epoch — record the take while this list plays, or pass at:".warn
			};
			player.isKindOf(MIDIItemPlayer).not.if {
				^"EventList.addItem: % is not a MIDI take/player (still recording?)"
					.format(player).warn
			};
			epoch = player.recordEpoch;
			epoch.isNil.if {
				^"EventList.addItem: take has no recordEpoch (recorded in an older session/class?) — pass at:".warn
			};
			sl = ep[\list] ? this;   // the epoch's detached clock, never the live list
			env = ep[\tempoEnv];
			fromWall = sl.beatToWall(ep[\fromBeat], env);
			whenFn = { |e| sl.wallToBeat(epoch + e.timestamp - ep[\seconds] + fromWall, env) };
		};
		offset.notNil.if { var f = whenFn; whenFn = { |e| f.(e) + offset } };
		^this.prInsertItemEvents(player, whenFn, voice, mk ?? { this.prItemMk(player) })
	}

	// followTrack: on a MIDI take: ONE \mi2 event instead of flattened notes, so
	// the follow decision is made at play time and survives later edits to this
	// list's map. followTrack: false plays the recorded seconds (sealed \mi2, the
	// way a \track \mi2 does); \list / \stamp / \marks / \auto / a number / a map
	// follow as on a hand-written \mi2 (prEmitMi2Follow). align: rides into the
	// event as the \mi2 blend, not a nested list. Every other keyword goes into
	// the event unchanged (fromBeat:, toBeat:, params:, tempo: ...).
	//
	//     \lick.addItem(MIDIItem(\x).take(2), followTrack: false)
	//
	// when: is the list beat of the take timestamp the source anchors on — the
	// map's t0 for marks / a map, else the take's start — taken from the
	// recorded placement (at: nil, the epoch's clock, like the flattened path),
	// \original (this list's current clock) or a numeric at:. grid: is ignored.
	prAddItemMi2 { |player, at, voice, mk, offset, align, kwargs|
		var ev = (newType: \mi2, player: player), src, origin, when, m, d, tm;
		player.isKindOf(MIDIItemPlayer).not.if {
			^"EventList.addItem: % is not a MIDI take/player (still recording?)".format(player).warn
		};
		kwargs.pairsDo { |k, v| ev[k] = v };
		align !? { ev[\align] = align };
		voice !? { ev[\voice] = voice };
		(mk ?? { this.prItemMk(player) }) !? { |k| ev[\mk] = k };
		player.source.tryPerform(\name) !? { |n| ev[\name] = n.asString.asSymbol };
		src = EventList.prFollowValue(ev[\followTrack]);
		(src == \auto).if {
			src = case
			{ player.tryPerform(\retimed) == true } { 1 }
			{ this.prHasMarks(player) } { \marks }
			{ \stamp }
		};
		(src == \marks).if {
			// split statements: see itemAnchorBeat's NB on the inlined .try
			tm = { player.tempomap }.try;
			src = tm
		};
		// prEmitMi2Follow's srcOrigin, for the sources whose item beat 0 is not the
		// take's start; a Function source is only known at play time — start
		origin = (src.notNil and: { src.isKindOf(Function).not } and: { src.respondsTo(\timeAt) }).if {
			m = src.isKindOf(MonoMap).if { src.asAbsolute.asAnchorTempoMap } { src };
			m.tryPerform(\t0) ?? {
				d = (m.tryPerform(\timeDomain) !? (_.first)) ? 0;
				(d != 0).if { d } { player.start ? 0 }
			}
		} { player.start ? 0 };
		when = case
		{ at.isNil } {
			this.prItemEpochBeat(player, origin) ?? {
				^"EventList.addItem: no play epoch — record the take while this list plays, or pass at:".warn
			}
		}
		{ at == \original } {
			this.prItemBeat(player, origin) ?? {
				^"EventList.addItem: at: \\original needs a take with a recordPlayEpoch (recorded against a playing list) — pass a beat instead".warn
			}
		}
		{ at };
		ev[\when] = when + (offset ? 0);
		^[this.add(ev)]
	}

	// Place an audio Take at an explicit beat: ONE tempo-follow \audioItem event,
	// inserted through `add` so it shares the normal preview path
	// (nextPreviewOffset -> storeAndPreview, which already routes audio-follow
	// events through AudioItem.tempoFollowActions). prInsertItemEvents cannot be
	// reused — it iterates player.midiEvents and reads player.source, and a Take
	// has neither.
	//
	// The event is exactly what a hand-written one would be: type \audioItem,
	// followTrack: \auto (follow, automatic source), start: 0, and every extra
	// keyword the caller passed (kwargs) — followTrack: \marks, fromBeat:, amp:, ...
	// No source clock is chosen here: AudioItem.prResolveSourceMap does that at
	// prepare time (\auto: the marks, else the record stamp, else the list clock), and sets the
	// origin / latency rules itself for named sources like \marks.
	//
	// Numeric at: only. at: nil (recorded placement) and at: \original need a wall
	// reference that survives a restart, which the archive does not persist yet —
	// deferred, see audioitem-placement-proposal.md §3. align: is the audio
	// quantize strength (AudioItem.tempoFollowActions), not a nested list. Guards answer the warning String, the
	// same contract as addItem's own guards.
	prAddAudioItem { |player, at, voice, offset, align, kwargs|
		var ev;
		// at: nil / \original — the recorded placement: the list beat the record
		// event fired on, which a stamped take carries (persisted in its archive).
		// Its beat axis starts there, so marks written on it (TakeGui on a stamped
		// take) land where they were played.
		((at.isNil) or: { at == \original }).if {
			at = AudioItem.stampWhen(player.name, player.num) ?? {
				^"EventList.addItem: % take % has no record stamp, so no recorded placement — pass at: a beat"
					.format(player.name, player.num).warn
			}
		};
		at.isNumber.not.if {
			^"EventList.addItem: at: must be a beat, nil or \\original (got %)".format(at).warn
		};
		ev = (
			when: at + (offset ? 0),
			newType: \audioItem,
			followTrack: \auto,
			item: player.name,
			take: player.num,
			start: 0
		);
		voice !? { ev[\voice] = voice };
		align !? { ev[\align] = align };   // quantize strength, AudioItem.tempoFollowActions
		// take.selection(n) chose a saved selection, as MIDIItemPlayer.selection does
		player.tryPerform(\selectionIndex) !? { |i| ev[\selection] = i };
		(kwargs ? []).pairsDo { |k, v| ev[k] = v };
		// a named source the take lacks is a mistake worth refusing here, at the
		// call, rather than a warning at every prepare
		((EventList.followSource(ev) == \marks) or: { ev[\marks].notNil and: { ev[\marks] != false } }).if {
			TakeArchive.loadMarks(player.name, player.num,
				AudioItem.marksVersionOf(ev, player.name, player.num)
					?? { (ev[\marks].isNumber).if { ev[\marks] } }).isNil.if {
				^"EventList.addItem: % take % has no selection % — mark it in take.gui first"
					.format(player.name, player.num, ev[\selection] ?? { ev[\marksVersion] } ? "").warn
			}
		};
		// array return, matching addItem's other paths
		^[this.add(ev)]
	}

	// align mode nests the take and blends both its entry and interior placement.
	// Entry placement is fixed at insert time; reinsert to change align.
	prAddItemNested { |player, at, voice, mk, offset, align, grid|
		var mkName = mk ?? { this.prItemMk(player) };
		// Keep the child anonymous: named EventLists are reused and would accumulate
		// events, and an anon list's voices get a private namespace (anonN_voice), so
		// two nested takes on \default no longer share (and steal) one mono voice.
		var child = player.asAnonEventList(mkName ? \default);
		var when = at ?? {
			// The child starts at its tempomap t0, not the take start.
			var tOff = { player.tempomap.t0 }.try;
			var b = this.prItemEpochBeat(player, tOff ? 0) ?? {
				^"EventList.addItem: align: needs a take with a recordPlayEpoch (recorded against a playing list) — pass at: as well".warn
			};
			b.blend(b.round(grid ?? { this.prAlignGrid(b) }), align)
		};
		voice !? { child.events.do { |e| e[\voice] = voice } };
		^[this.add((
			when: when + (offset ? 0),
			newType: \eventList,
			eventList: child,
			align: align,
			name: player.source.tryPerform(\name) !? { |n| n.asString.asSymbol }))]
	}

	// Choose the coarsest common subdivision close to the performed entry beat.
	prAlignGrid { |beat, tol = 0.12|
		#[1, 0.5, 0.33333333333333, 0.25, 0.16666666666666, 0.125].do { |g|
			((beat - beat.round(g)).abs <= tol).if { ^g }
		};
		^1
	}

	// Resolve a take-relative time in the clock captured at recording, for nested inserts.
	prItemEpochBeat { |player, tOff = 0|
		var ep = player.tryPerform(\recordPlayEpoch) ? lastPlayEpoch;
		var sl, env, epoch;
		ep ?? { ^nil };
		epoch = player.tryPerform(\recordEpoch) ?? { ^nil };
		sl = ep[\list] ? this;   /* the epoch's detached clock, never the live list */
		env = ep[\tempoEnv];
		^sl.wallToBeat(epoch + tOff - ep[\seconds] + sl.beatToWall(ep[\fromBeat], env), env)
	}

	// beat in THIS list's CURRENT frame that sounds at the take's recorded wall
	// moment (player.recordWall) — the wall-preserving b0 for a sealed
	// followTrack: \eventList insert. Change the tempoMap FIRST, then call: the
	// wall moment is fixed by the take's baked epoch, the beat is resolved
	// against whatever this list's clock is NOW. Composed through this.tempoEnv
	// (bare wallToBeat with nil env would ignore \tempoTrack events). nil for
	// takes without a recordPlayEpoch.
	// Frame-origin conversion: recordWall counts from the RECORDED playthrough's
	// beat 0, but a tempoMap wall frame is rebased by its t0 (first selected
	// note) — a selection-map guide plays t0 EARLIER than the flat playthrough
	// the take heard. Convert recorded wall -> source timestamps (+ srcT0) ->
	// this list's rebased frame (- dstT0), else the take lands t0 late relative
	// to the guide. Limitation: a rebase done outside the tempoMap (e.g. a flat
	// list whose player.start was set) is invisible to the epoch snapshot.
	itemStartBeat { |player| ^this.prItemBeat(player, 0) }

	// The list beat at which the take's FIRST MARKED NOTE was played — i.e. the
	// right value for addItem's at:, which positions that note rather than the
	// take's start. (itemStartBeat is the take's start, so passing it instead puts
	// the whole take early by the recorded distance from the start to the first
	// mark.) With no saved selection there is no map, addItem positions timestamp 0
	// instead, and this returns itemStartBeat to match. Round to land on the grid:
	//   e.addItem(p, at: e.itemAnchorBeat(p).round(1))
	// NB deliberately split into statements: with the `{...}.try` inlined in the
	// prItemBeat argument list, the closure's caught throw (no-selection tempomap)
	// corrupted the pending call frame in the 3.14.0-dev build — prItemBeat then
	// fired against a garbage receiver ("Message 'prItemBeat' not understood",
	// receiver a derived MIDIItemPlayer). Split form is immune. 2026-08-07.
	itemAnchorBeat { |player|
		var tOff = { player.player.tempomap.t0 }.try;
		^this.prItemBeat(player, tOff ? 0)
	}

	// beat in this list's current frame at which `tOff` seconds into the take sounded
	prItemBeat { |player, tOff = 0|
		^player.player.tryPerform(\recordWall) !? { |w|
			var ep = player.player.recordPlayEpoch;
			var srcT0 = (ep !? { this.prListT0(ep[\list]) }) ? 0;
			var dstT0 = t0 ? 0;
			this.wallToBeat(w + tOff + srcT0 - dstT0, this.tempoEnv)
		}
	}

	/* A list's t0. Epoch snapshots archived before the AnchorMap migration hold
	   an AnchorTempoMap that carries its own t0 and no list t0. */
	prListT0 { |list|
		^list.tempoMap.isKindOf(MonoMap).if { list.t0 } { list.tempoMap.tryPerform(\t0) }
	}

	// Normalize first, then infer type and fan out. \when arrays zip other arrays;
	// a \voice array with scalar \when creates simultaneous events.
	add { |...args, kwargs|
		var event, previewOffset, when = args[0];
		args[1].isKindOf(Pattern).if { ^this.addPattern(when ? 0, args[1]) };
		when.isKindOf(Event).if {
			event = when
		} {
			event = kwargs.asEvent;
			when.notNil.if { event[\when] = when }
		};
		// eventList: is only ever meaningful on an \eventList event, so infer the type
		// rather than making every nesting call spell out newType:
		(event[\eventList].notNil and: { event[\newType].isNil }).if {
			event[\newType] = \eventList
		};
		event[\when].isKindOf(Array).if {
			var whens = event[\when];
			var n = whens.size;
			var previewOffsets = this.nextPreviewOffset(whens);
			^n.collect { |i|
				var ev = this.getSlice(event, i, n);
				this.dispatch(ev, { |e| this.storeAndPreview(e, previewOffsets[i]) });
				ev
			}
		};
		event[\voice].isKindOf(Array).if {
			^this.expandEvent(event[\voice].size, event)
		};
		previewOffset = this.nextPreviewOffset(event[\when] ? 0);
		this.dispatch(event, { |e| this.storeAndPreview(e, previewOffset) });
		^event
	}

	// Return beat offsets from the current preview batch's first event. This mutates
	// the batch window and must be called exactly once per add operation.
	nextPreviewOffset { |when|
		var now = SystemClock.seconds;
		var first = when.isKindOf(Array).if { when[0] } { when };
		// Cache the tempo environment once per preview batch.
		(now >= batchEndTime).if {
			batchFirstWhen = first;
			batchTempoEnv = nil;
			batchMonoStates = IdentityDictionary.new;
		};
		batchEndTime = now + batchWindow;
		^when.isKindOf(Array).if {
			when.collect { |w| w - batchFirstWhen }
		} {
			when - batchFirstWhen
		}
	}

	// Add every slice of a multi-valued event.
	expandEvent { |numSlices, event|
		^numSlices.collect { |index| this.add(this.getSlice(event, index, numSlices)) }
	}

	// Slice arrays with clipAt. Zero-argument functions resolve at add time with
	// ~x, ~n, ~whens and sibling values in scope.
	getSlice { |event, index, numSlices|
		var scratch = ();
		var hasFunc = false;
		var out = ();
		var opaque = ();
		event.keysValuesDo { |key, val|
			// Env and Tuple values are atomic; other arrays contribute one slice.
			var v = (val.isKindOf(Env) or: { val.isKindOf(Tuple3) } or: { val.isKindOf(Tuple4) })
				.if { val }
				{ val.isArray.if { val.clipAt(index) } { val } };
			case
				// Preserve callbacks for the play path.
				{ v.isKindOf(Function) and: { EventList.prKeepsFunction(event, key) } }
					{ scratch[key] = v; opaque[key] = v }
				{ v.isKindOf(Function) and: { v.numArgs == 0 } }
					{ scratch[key] = v; hasFunc = true }
				// a one-arg Function falls through unresolved on purpose: it is a
				// lazy value, and resolveEvent gives it the clock context per slice
				{ scratch[key] = v }
		};
		// Retain slice position for callbacks, which run after ~x and ~n are removed.
		opaque.notEmpty.if {
			scratch[\sliceIndex] = index;
			scratch[\sliceCount] = numSlices;
		};
		// nothing to resolve: skip LambdaEnvir entirely (hence scratch, not out)
		hasFunc.not.if { ^scratch };
		scratch[\x] = index;
		scratch[\n] = numSlices;
		scratch[\whens] = event[\when].asArray;
		{
			var le = LambdaEnvir(scratch);
			le.use { scratch.keysDo { |key|
				out[key] = opaque.includesKey(key).if { opaque[key] } { le.at(key) }
			} };
		}.value;
		[\x, \n, \whens].do { |key| out.removeAt(key) };
		^out
	}

	addContext { |...args, kwargs|
		var event;
		args[0].isKindOf(Event).if {
			event = args[0]
		} {
			event = (when: args[0] ? 0) ++ kwargs.asEvent
		};
		this.dispatch(event, { |e| context.add(e) });
		^event
	}

	dispatch { |event, sink|
		routes.keysValuesDo { |key, type|
			event[key].notNil.if {
				event.put(\type, type);
				addFunc !? { addFunc.(event, this) };
				sink.(event);
				^this
			}
		};
		autoExpand.if {
			event.select { |v, k| routes[k].isNil }.values
				.any { |i| i.rank > 0 }.if {
				event.asPairs.flop.collect { |i| i.asEvent }
					.do { |e| this.dispatch(e, sink) };
				^this
			};
		};
		// newType: wins, then an explicit type:, then the list's default
		event.put(\type, event[\newType] ? event[\type] ? defaultType);
		// \midiItem is a readable alias for \mi2 (MIDI-Item2.sc); store the real
		// name so every type == \mi2 check below still matches.
		(event[\type] == \midiItem).if { event[\type] = \mi2 };
		addFunc !? { addFunc.(event, this) };
		this.prStampVoice(event);
		sink.(event);
		^this
	}

	/*
	 Address a \keyFrame event's voice (VoiceSpace's persistent instance):
	   voice:  as given, else
	   name:   the part label — \pad.add(0, defName: ...) drives voice \pad, else
	   ndef:   the proxy's key — k.add(0, ndef: \verb) drives voice \verb, else
	   \default (left nil; resolveEvent fills it).
	 name beats ndef: so a part keeps one voice: \fx.add(0, ndef: \verb) then
	 \fx.add(4, mix: 0) both land on \fx. Note lists are untouched — there a voice
	 has no lifecycle, so deriving it buys nothing.

	 Then a keyframe without ndef: inherits the ndef: of this list's latest earlier
	 keyframe on the same voice, so every keyframe of an Ndef voice carries ndef: —
	 which is what lets shouldPlay recognise its automation (solo ignores it)
	 without scanning the list per event. Backward only: a voice's first keyframe
	 must name ndef:.
	*/
	prStampVoice { |event|
		((event[\type] ? \keyFrame) != \keyFrame).if { ^this };
		event[\voice] ?? {
			event[\voice] = event[\name] ?? {
				event[\ndef] !? { |n| EventList.ndefVoiceKey(n) }
			}
		};
		(event[\ndef].isNil and: { event[\voice].notNil }).if {
			events.reverseDo { |e|
				((e[\voice] == event[\voice]) and: { e[\ndef].notNil }).if {
					event[\ndef] = e[\ndef];
					^this
				}
			}
		}
	}

	*ndefVoiceKey { |ndef|
		^ndef.isKindOf(NodeProxy).if {
			(ndef.tryPerform(\key) ? ndef.identityHash).asSymbol
		} { ndef.asSymbol }
	}

	/* Answer this, not the Set the assignment evaluates to, so the setters chain:
	   EventList(\chorus).solo_([\vox, \altVox]).play. */
	solo_ { |val| solo = val.notNil.if { val.asArray.as(Set) }; ^this }
	mute_ { |val| mute = val.notNil.if { val.asArray.as(Set) }; ^this }

	/*
	 A nesting CONTEXT is what a nested \eventList event hands its child: the
	 (only:, mute:) narrowing read by shouldPlay, and the `outer` environment its
	 lazy values and callbacks read. Threaded through prepare rather than written
	 onto the child, so one list can be nested twice under different contexts.

	 only/mute NARROW rather than replace: a nest's pair stacks in front of what it
	 inherited (\next) and prCtxPasses demands every link, so mutes union and
	 restrictions intersect. Both branches must carry \next — the no-pair one used
	 to copy the inherited pair's FIRST link only, flattening any deeper chain. A
	 nest can no longer re-reveal what an outer level muted; mute at the level that
	 should hear it, or use the child's own mute_.

	 `only:` is "this insertion contributes only these voices" — arrangement, not
	 the transient solo. It applies to the subtree, never to its own carrier (which
	 the PARENT's context tests). `solo:` on a nest has always meant this and stays
	 an alias; naming both warns and takes only:. A play-level solo is leaf-level:
	 prPasses passes \eventList events through, so it reaches the voices inside.
	 Soloing a section whole is play(fromSection:).

	 outer STACKS the same way, nearest first: with: beats the parent list's env,
	 which beats what was inherited further up, key by key.
	*/
	*prNestCtx { |event, list, inherited|
		var o = event[\only], s = o ? event[\solo], m = event[\mute], w = event[\with];
		var outer, met;
		/* Solo/mute reach inside a nest. A solo naming the nest itself is satisfied
		   there: its subtree plays unnarrowed by that solo. Otherwise the solo goes
		   down leaf-level. The parent list's own solo_/mute_ join the chain the
		   same way, and the global EventList.solo_ is marked met (\soloMet) so
		   shouldPlay skips it below a nest it named: EventList.solo_(\mid) hears a
		   nested \mid whole. (A nest a mute names never gets here.) */
		met = this.prSoloMet(inherited) or: {
			globalSolo.notNil and: { this.prMatches(event, globalSolo) }
		};
		inherited = this.prReleaseSolo(inherited, event);
		list !? {
			inherited = this.prNarrowCtx(inherited,
				list.solo !? { |ls| this.prMatches(event, ls).not.if { ls } },
				list.mute)
		};
		outer = inherited !? { |i| i[\outer] };
		((o.notNil) and: { event[\solo].notNil } and: { o != event[\solo] }).if {
			"EventList: nest names both only: % and solo: % — they mean the same thing; "
				"using only:".format(o, event[\solo]).warn
		};
		list !? { outer = this.prStackOuter(this.prEnvOuter(list), outer) };
		w    !? { outer = this.prStackOuter(w, outer) };
		((s.notNil) or: { m.notNil }).if {
			^(solo:  s !? { s.asArray.as(Set) },
			  mute:  m !? { m.asArray.as(Set) },
			  outer: outer,
			  soloMet: met.if { true },
			  next:  inherited)
		};
		((inherited.isNil) and: { outer.isNil } and: { met.not }).if { ^nil };
		^(solo:  inherited !? { |i| i[\solo] },
		  mute:  inherited !? { |i| i[\mute] },
		  outer: outer,
		  soloMet: met.if { true },
		  next:  inherited !? { |i| i[\next] })
	}

	// Has a nest above already satisfied the global solo?
	*prSoloMet { |ctx|
		ctx ?? { ^false };
		^(ctx[\soloMet] == true) or: { this.prSoloMet(ctx[\next]) }
	}

	// `near` wins key by key; neither input is mutated and neither may be a nil-free
	// assumption — a nest with no with: and a list with an empty env both answer nil.
	*prStackOuter { |near, far|
		var out;
		near ?? { ^far };
		out = Event.new;
		far !? { far.keysValuesDo { |k, v| out[k] = v } };
		near.keysValuesDo { |k, v| out[k] = v };
		^out
	}

	// A list's env as an outer bundle, minus the sequencing bookkeeping (envExclude).
	*prEnvOuter { |list|
		var out, e = list.env;
		e ?? { ^nil };
		e.keysValuesDo { |k, v|
			envExclude.includes(k).not.if { out = (out ? Event.new).put(k, v) }
		};
		^out
	}

	/*
	 The pushed-durs protocol, both halves — keep them together.

	 `durs:` is a RHYTHM in beats: a beats-string ("q e e"), a numeric array, or
	 rank 2 for one rhythm PER VOICE (as SynthVVST.isExpandable reads midinote).
	 Both halves map it to second spans; the question is whose clock.

	 followTrack: true moves a child's PLACEMENT to the parent but not its tempoEnv
	 (prExpandList passes childPlace, no env), so the child's own ~secsFor is the
	 wrong clock. The parent publishes spans keyed by event name; the child prefers
	 them, falling back to its own:

	   f.add(8, eventList: \chorus, followTrack: true,
	         with: { EventList.pushDurs(\chorus) });
	   g.add(2, name: \vox, durs: "e e e e e E X q",
	         sv: { SynthVVST(\an2, [dur: EventList.pushedDurs, ...]).build });

	 The braces on with: are load-bearing: that Function is resolved by the PARENT,
	 with its ~secsFor. Without them it evaluates at add time with no clock; a
	 Function nested inside a with: Event resolves in the CHILD's namespace — the
	 clock we are escaping.
	*/
	*prDursKey { ^\parentDurs }

	// ONE rhythm, or nil. A Function is deliberately not one: `durs: { ...~secsFor }`
	// is the older idiom that already answers seconds; re-mapping would double it.
	*prAsBeats { |val|
		val.isString.if { ^val.beats };
		(val.isSequenceableCollection and: { val.every(_.isNumber) }).if { ^val };
		^nil
	}

	// A rhythm mapped to second spans, SHAPE PRESERVED: flat answers flat, rank 2
	// (per voice) answers per voice. nil if `val` is not a rhythm at all — a
	// Function, or a ragged array — rather than half-converting. One level only.
	*prDursFor { |val, origin = 0, secsFor|
		var flat = this.prAsBeats(val), rows;
		flat.notNil.if { ^flat.mapDeltasFrom(origin, secsFor) };
		((val.isSequenceableCollection) and: { val.isString.not }
			and: { val.isEmpty.not }).if {
			rows = val.collect { |v| this.prAsBeats(v) };
			rows.every(_.notNil).if {
				^rows.collect { |r| r.mapDeltasFrom(origin, secsFor) }
			}
		};
		^nil
	}

	/*
	 Parent half. Harvest every named event of `child` carrying a `durs:` rhythm and
	 answer an outer bundle mapping name -> second spans on THIS event's clock.
	 Call inside a lazy with: on the nesting event.

	 Origin is the child's beat over rate — ~secsFor is already anchored at the
	 nesting event's when, and reading our own sibling ~tempo/~stretch keeps that
	 correction off the caller. One level: a grandchild's rhythm is not seen.
	*/
	*pushDurs { |child|
		var list = child.isKindOf(EventList).if { child } { EventList.at(child) };
		var secsFor = ~secsFor, rate, out = Event.new;
		list ?? {
			"EventList.pushDurs: no list named % — pushing nothing".format(child).warn;
			^Event.new.put(this.prDursKey, out)
		};
		secsFor ?? {
			"EventList.pushDurs: no ~secsFor in scope — call it inside a lazy with: "
				"({ EventList.pushDurs(%) }), not as a bare value".format(child).warn;
			^Event.new.put(this.prDursKey, out)
		};
		rate = (~tempo ? 1) / (~stretch ? 1);
		list.events.do { |ev|
			var name = ev[\name], w = ev[\when] ? 0;
			var durs = this.prDursFor(ev[\durs], w / rate, secsFor);
			(name.notNil and: { durs.notNil }).if { this.prPutPushed(out, name, w, durs) }
		};
		^Event.new.put(this.prDursKey, out)
	}

	/* Pushed spans are keyed name -> child when -> spans, so the slices of a
	   multi-`when` add (same name) each get their own. Durs are Arrays, so a
	   Dictionary entry is unambiguous; a bare Array (hand-built bundle) still reads. */
	*prPutPushed { |out, name, when, durs|
		out[name] = (out[name] ?? { Dictionary.new }).put(when, durs);
		^out
	}
	*prPushedAt { |entry, when|
		entry.isKindOf(Dictionary).not.if { ^entry };
		entry[when] !? { |d| ^d };
		entry.keysValuesDo { |k, v| ((k - when).abs < 1e-6).if { ^v } };
		^nil
	}

	/*
	 Child half. The parent's pushed spans if nested under a pushDurs bundle, else
	 this event's own `durs:` through its own ~secsFor; `beats` overrides durs:.
	 Per-voice rhythms answer per-voice spans, so a multi-voice take indexes:

	   sv: { var d = EventList.pushedDurs;
	         2.collect { |v| SynthVVST(\mo2, [dur: d[v], ...]).build } }

	 Call it DIRECTLY inside an already-lazy value — only keys ON the event are
	 resolved, so `dur: { EventList.pushedDurs }` in a params array is never called
	 and the Function reaches the render, freezing calcCacheKey. nil when there is
	 no rhythm, leaving dur unset rather than inventing one.
	*/
	*pushedDurs { |beats|
		var name = ~name, pushed = currentEnvironment.at(this.prDursKey);
		var secsFor = ~secsFor, raw;
		(name.notNil and: { pushed.notNil }).if {
			pushed[name] !? { |e| this.prPushedAt(e, ~when ? 0) !? { |d| ^d } }
		};
		raw = beats ? ~durs;
		raw ?? { ^nil };
		secsFor ?? {
			"EventList.pushedDurs: no ~secsFor in scope — call it directly inside an "
				"already-lazy value (dur: EventList.pushedDurs)".warn;
			^nil
		};
		^this.prDursFor(raw, 0, secsFor)
	}

	// An event must pass BOTH this list's own solo/mute and any narrowing the
	// nesting context carries: a list muted in place stays muted when nested, and a
	// context's solo: can only narrow, never reveal. With no context this is exactly
	// the list's own filter.
	shouldPlay { |event, ctx|
		^this.prPasses(event, solo, mute)
			and: { this.prPasses(event,
				EventList.prSoloMet(ctx).not.if { globalSolo }, globalMute) }
			and: { this.prCtxPasses(event, ctx) }
	}

	/* Contexts CHAIN through \next: a play(solo:) narrowing is stacked in front of
	   whatever nesting context the list was already handed, and an event must pass
	   every link. Stacking rather than overwriting keeps "narrow only, never
	   reveal" true one level deeper — a nested list soloed in place stays narrowed
	   when the outer play() also solos. A ctx with no \next behaves exactly as
	   before. */
	prCtxPasses { |event, ctx|
		ctx ?? { ^true };
		^this.prPasses(event, ctx[\solo], ctx[\mute]) and: {
			this.prCtxPasses(event, ctx[\next])
		}
	}

	/* Front a ctx with one more solo/mute narrowing. Answers the original ctx when
	   there is nothing to narrow, so the common path allocates nothing. */
	*prNarrowCtx { |ctx, solo, mute|
		((solo.isNil) and: { mute.isNil }).if { ^ctx };
		^(solo:  solo !? { solo.asArray.as(Set) },
		  mute:  mute !? { mute.asArray.as(Set) },
		  outer: ctx !? { |c| c[\outer] },
		  next:  ctx)
	}

	// match solo/mute tokens against BOTH the event's name and its voice, so
	// voices (\chords, \chords2, ...) can be muted/soloed even when name is nil.
	*prMatches { |event, set|
		var keys = [event[\name], event[\voice]].reject(_.isNil).collect(_.asString);
		^keys.notEmpty and: { set.any { |s| keys.any { |k| k.contains(s.asString) } } }
	}

	// ctx with every link whose solo names `event` (a nest) released, copying only
	// what changes.
	*prReleaseSolo { |ctx, event|
		var next;
		ctx ?? { ^nil };
		next = this.prReleaseSolo(ctx[\next], event);
		(ctx[\solo].notNil and: { this.prMatches(event, ctx[\solo]) }).if {
			^ctx.copy.put(\solo, nil).put(\next, next)
		};
		^(next === ctx[\next]).if { ctx } { ctx.copy.put(\next, next) }
	}

	prPasses { |event, soloSet, muteSet|
		var keys = [event[\name], event[\voice]].reject(_.isNil).collect(_.asString);
		soloSet.notNil.if {
			/* A nest is a container, not a voice, and usually has neither key
			   (section() writes \section, not \name) — rejecting it would skip the
			   section before the narrowing reached inside. It passes; prNestCtx
			   decides whether the solo narrows its children. Mute still applies,
			   so muting a named nest silences it. */
			(event[\type] == \eventList).if { ^this.prPasses(event, nil, muteSet) };
			/* Ndef automation is not a source: soloing an instrument should still
			   hear the effects it plays through move as written. Solo ignores it;
			   mute still applies — and for an Ndef voice mute skips the AUTOMATION
			   only, the proxy keeps sounding (stop it to silence it). */
			(event[\ndef].notNil and: { (event[\type] ? \keyFrame) == \keyFrame }).if {
				^this.prPasses(event, nil, muteSet)
			};
			keys.isEmpty.if { ^false };
			^soloSet.any { |s| keys.any { |k| k.contains(s.asString) } }
		};
		(muteSet.notNil and: { keys.isEmpty.not }).if {
			^muteSet.any { |s| keys.any { |k| k.contains(s.asString) } }.not
		};
		^true
	}

	// Preview uses one raw-event tempo environment per batch. A \tempoTrack added
	// mid-batch affects playback but not the rest of that batch's previews.
	prPreviewTempoEnv {
		^batchTempoEnv ?? { batchTempoEnv = this.tempoEnv(events) }
	}

	// Convert a preview beat offset through the list's position-dependent clock.
	prPreviewDelay { |previewOffset, tempoEnv|
		^(this.beatToWall(batchFirstWhen + previewOffset, tempoEnv)
			- this.beatToWall(batchFirstWhen, tempoEnv)).max(0)
	}

	// Use the normal nesting compiler for previews too. The insertion keeps its
	// score beat (for followTrack and lazy clock context), but its onset is moved
	// to the preview offset. Calling the child through Event.play loses that frame
	// and starts a separate child transport which can replace another preview.
	prPreviewListActions { |event, previewOffset, tempoEnv|
		var when = event[\when] ? 0;
		var onset = this.prPreviewDelay(previewOffset, tempoEnv);
		var wall = this.beatToWall(when, tempoEnv);
		var place = { |beat| onset + this.beatToWall(beat, tempoEnv) - wall };
		// place carries the preview onset; wallAt must not (pushDurs needs a pure
		// score function). nil here left every pushed dur nil.
		var wallAt = { |beat| this.beatToWall(beat, tempoEnv) };
		^this.prExpandList(event, onset, place, when, IdentitySet[], nil, wallAt)
	}

	storeAndPreview { |event, previewOffset|
		this.prStampSource;
		events.add(event);
		(preview.notNil and: { this.shouldPlay(event) }).if {
			var resolved = this.resolveEvent(event);
			var tempoEnv = this.prPreviewTempoEnv;
			previewPrep !? { previewPrep.(resolved, this) };
			EventList.prArmForPlay([resolved]);
			(resolved[\type] == \eventList).if {
				this.prPreviewListActions(resolved, previewOffset, tempoEnv).do { |item|
					SystemClock.sched(item[\time].max(0), { item[\send].value; nil })
				};
				^this
			};
			// \mi2 follow: same compiler as prepare (fromBeat/toBeat/align/followTrack),
			// placed at the preview onset. One Routine, not a sched per note — dense
			// takes overflow SystemClock's queue (see fire). Sends self-bundle at
			// +latency, so wake them latency early as fire does.
			this.prIsMi2Follow(resolved).if {
				var when = resolved[\when] ? 0;
				var onset = this.prPreviewDelay(previewOffset, tempoEnv);
				var wall = this.beatToWall(when, tempoEnv);
				var lat = Server.default.latency ? 0.2;
				var sorted = this.prEmitMi2Follow(resolved, tempoEnv, when,
					{ |beat| onset + this.beatToWall(beat, tempoEnv) - wall })
					.asArray.sort { |a, b| (a[\time] ? 0) <= (b[\time] ? 0) };
				Routine {
					var t = 0;
					sorted.do { |item|
						var due = ((item[\time] ? 0) - lat).max(0);
						(due - t).max(0).wait;
						t = t.max(due);
						item[\send].value
					}
				}.play(SystemClock);
				^this
			};
			this.prIsAudioFollow(resolved).if {
				this.prAudioFollowActions(resolved, tempoEnv, batchFirstWhen).do { |pair|
					SystemClock.sched(pair[0], { pair[1].value; nil })
				}
			} {
				resolved[\eventListMonoRun].notNil.if {
					var actions = this.prEmitMono(resolved, { |beat|
						this.prPreviewDelay(beat - batchFirstWhen, tempoEnv)
					}, batchFirstWhen, batchMonoStates);
					actions.do { |item|
						SystemClock.sched(item[\time], { item[\send].value; nil })
					}
				} {
					var split = this.prSplitArmedFollow(resolved, tempoEnv, batchFirstWhen);
					split[1].do { |pair|
						SystemClock.sched(pair[0], { pair[1].value; nil })
					};
					SystemClock.sched(
						this.prPreviewDelay(previewOffset, tempoEnv),
						{ EventList.prStartEffect(split[0].copy).play; nil }
					)
				}
			}
		}
	}

	preview_ { |val|
		var wasOff = preview.isNil;
		preview = val;
		(wasOff and: { val.notNil }).if { this.setupContext }
	}

	setupContext {
		context.do { |e| this.resolveEvent(e).copy.put(\when, 0).play }
	}

	// evts defaults to this list's own events; VoiceSpace passes its filtered
	// (scoped + shouldPlay) set so the tempo derivation matches what it plays.
	extractTempo { |evts|
		var tl = List[];
		(evts ? events).do { |ev|
			ev[\tempoTrack] !? { |v| tl.add([ev[\when] ? 0, v]) }
		};
		tl.sort({ |a, b| a[0] < b[0] });
		^tl
	}

	timelineToEnv { |timeline, initial|
		var levels = [initial];
		var times = [];
		var curves = [];
		var curBeat = 0, curLevel = initial;
		timeline.do { |pair|
			var beat = pair[0];
			var val = pair[1].asRamp;
			var dt = beat - curBeat;
			(dt > 0).if {
				levels = levels.add(curLevel);
				times = times.add(dt);
				curves = curves.add(\step);
			};
			case
				{ val.isNumber } {
					levels = levels.add(val);
					times = times.add(0);
					curves = curves.add(\step);
					curLevel = val;
					curBeat = beat;
				}
				{ val.isKindOf(Tuple3) } {
					var resolved = val.at1.value;
					levels = levels.add(resolved);
					times = times.add(val.at2);
					curves = curves.add(val.at3);
					curLevel = resolved;
					curBeat = beat + val.at2;
				}
				{ val.isKindOf(Env) } {
					levels = levels.add(val.levels[0]);
					times = times.add(0);
					curves = curves.add(\step);
					val.times.do { |t, i|
						levels = levels.add(val.levels[i+1]);
						times = times.add(t);
						curves = curves.add(val.curves.isArray.if { val.curves.wrapAt(i) } { val.curves });
					};
					curLevel = val.levels.last;
					curBeat = beat + val.times.sum;
				};
		};
		while { (times.size > 0) and: { times[0] == 0 } } {
			levels = levels.drop(1);
			times = times.drop(1);
			curves = curves.drop(1);
		};
		(times.size == 0).if {
			levels = [levels[0], levels[0]];
			times = [0];
			curves = [\step];
		};
		^Env(levels, times, curves)
	}

	// \tempoTrack values are dimensionless tempo MULTIPLIERS (identity = 1) on the
	// base tempo, NOT absolute beatDurs — so a recorded tempoMap and a \tempoTrack
	// automation compose. Identity is 1 (regions with no \tempoTrack keep the base
	// tempo). For a list with no tempoMap and beatDur 1 (the ParamSpace path), a
	// multiplier equals the old absolute sec/beat numerically.
	tempoEnv { |evts|
		var tl = this.extractTempo(evts);
		^(tl.size > 0).if {
			var env = this.timelineToEnv(tl, 1);
			// Validate here — the one place both directions share — rather than
			// throwing only from wallToBeat: a non-positive multiplier makes the
			// composed clock non-monotone, so playback is already wrong before any
			// capture-time inversion crashes.
			env.levels.any { |l| l <= 0 }.if {
				"EventList.tempoEnv: non-positive \\tempoTrack multiplier in % — beat<->wall mapping is not invertible"
					.format(env.levels).warn
			};
			env
		}
	}

	/*
	 The COMPOSED clock read as a rate — tempoMap and \tempoTrack together, unlike
	 tempoMap.tempo/bpm which see only the base map and answer a flat number
	 through any \tempoTrack ramp.

	 beatToWall answers POSITIONS, so a rate is a finite difference and `width` is the
	 interval it is taken over: width 1 is "how long is the beat starting here" (what a
	 metronome or a beat-synced delay wants), a small width approaches the instantaneous
	 tempo (what a tempo lane wants). Over a constant-slope map every width agrees.

	 For a DURATION rather than a rate, prefer secsFor/beatToWall differences directly —
	 those integrate the ramp exactly instead of approximating it over one interval.

	 tempoEnv defaults to prLazyTempoEnv: derived from RAW events, so calling this from
	 inside a lazy value cannot recurse back through resolvedEvents, while solo/mute
	 still scope it. Hoist it and pass it in when sweeping many beats.
	*/
	secPerBeatAt { |beat = 0, width = 1, tempoEnv|
		((width.isNumber.not) or: { width <= 0 }).if {
			Error("EventList.secPerBeatAt: width must be > 0, got %".format(width)).throw
		};
		tempoEnv = tempoEnv ?? { this.prLazyTempoEnv };
		^(this.beatToWall(beat + width, tempoEnv) - this.beatToWall(beat, tempoEnv)) / width
	}

	/*
	 secPerBeatAt as bpm. nil on a degenerate span rather than an infinity — same
	 guard, and same answer shape, as MonoMap.tempo.
	*/
	bpmAt { |beat = 0, width = 1, tempoEnv|
		var spb = this.secPerBeatAt(beat, width, tempoEnv);
		^(spb > 1e-9).if { 60 / spb }
	}

	/* §12 seam: this list's base clock. Stored as nil (flat, read through
	   beatDur) or a concrete beat -> sec AnchorMap NORMALIZED to start at beat 0,
	   second 0: a list clock is a shape read from beat 0, so prBaseWallAt answers
	   timeAt(beat) with no origin to subtract. The seconds removed go to t0.
	   Accepted: an AnchorMap; any MonoMap that bakes to one; a chain holding an
	   infinite MapSeq, kept as it is so the groove never runs out (a FunctionMap is
	   refused: freeze it with .sample(n)); a MIDIItemTempoMap or
	   AnchorTempoMap, curved ones included (read exactly from their breakpoints);
	   a legacy TempoMap; an Array, concatenated in order (trim closing spans with
	   fromBeat first). Anything else is refused. A concrete AnchorMap costs no
	   more per lookup than the old AnchorTempoMap did.
	   An infinite clock has no first anchor to become beat 0: its own beat 0 is
	   the list's, only the seconds shift. Edits (quantize, setBpm, alignTo...)
	   need anchors, so trim it first. */
	tempoMap_ { |map|
		var m, x0, y0;
		map.isArray.if {
			map.isEmpty.if {
				Error("EventList.tempoMap_: empty map array — pass nil to clear the clock").throw
			};
			map = map.reduce('++')
		};
		map.isNil.if {
			tempoMap = nil; t0 = 0
		} {
			m = this.prAsClockMap(map);
			m.isKindOf(AnchorMap).if { x0 = m.xs.first; y0 = m.ys.first } { y0 = m.at(0) };
			// Another list's clock (or a slice / edit of one) carries its t0 as a
			// Number origin on the seconds frame: add it, so the take recorded
			// against that list still lands. An \absolute map's y0 already is
			// take time; a hand-built one (origin nil) starts the list at its y0.
			t0 = (m.secOrigin ? 0) + y0;
			tempoMap = m.isKindOf(AnchorMap).if {
				AnchorMap(m.xs - x0, m.ys - y0,
					m.fromFrame, MapFrame(\sec, t0), m.extendBelow, m.extendAbove)
			} {
				((y0 == 0).if { m } { m + y0.neg })
					.withFrames(m.fromFrame, MapFrame(\sec, t0))
			};
		};
		// The beat->wall integral is keyed on tempoEnv IDENTITY only, but its
		// cumulative sums (prWallCum / prWallBase / prWallSubs) are integrals of
		// the BASE clock — swapping that clock under a retained tempoEnv (which
		// every caller holds across a batch: prepare, fire) would keep
		// serving the old map's seconds. Drop it; the next lookup rebuilds.
		prWallEnv = nil;
		^this
	}
	/* t0 without touching the clock: copies and snapshots carry it over, and the
	   edit methods keep it across a reshape. The clock's seconds frame is
	   restamped so the map handed out by the getter carries the same t0. */
	prSetT0 { |seconds|
		t0 = seconds ? 0;
		tempoMap !? {
			tempoMap = tempoMap.withFrames(tempoMap.fromFrame, MapFrame(\sec, t0))
		}
	}

	// an AnchorMap, or a symbolic chain when an infinite MapSeq keeps it from baking
	prAsClockMap { |map|
		var m = case
			{ map.isKindOf(MonoMap) } { map.bake }
			{ map.isKindOf(MIDIItemTempoMap) } {
				map.curved.if {
					/* the curve lives in invEnv's breakpoints (beat -> performed
					   time); read them as anchors, exact at any oversample */
					map.invEnv.asAnchorMap(\beat, \sec) + map.t0
				} { map.asMonoMap(origin: \absolute) }
			}
			{ map.isKindOf(TempoMap) } { map.asMonoMap }
			{ Error("EventList.tempoMap_: % is not a tempo map (expected an AnchorMap, "
				"another MonoMap, a MIDIItemTempoMap or a TempoMap)".format(map.class)).throw };
		/* a constant tempo (an AffineMap, or a chain that bakes to one) becomes
		   the same line as anchors at beats 0 and 1: exact under \carry, and its
		   offset becomes the list's t0 below */
		m.isKindOf(AffineMap).if { m = m.asAnchorMap(0, 1) };
		m.prIsPiecewise.not.if {
			Error(("EventList.tempoMap_: % holds a FunctionMap, which a list clock "
				"cannot. Freeze it with .sample(n)").format(m.class)).throw
		};
		m.mapsDimensions(\beat, \sec).not.if {
			Error(("EventList.tempoMap_: a list clock maps beat -> sec, this one maps "
				"% -> %. Bind the axes with withFrames(\\beat, \\sec)").format(
					m.fromFrame.dimension, m.toFrame.dimension)).throw
		};
		^m
	}

	// Straighten this list's clock: amount 1 = one constant tempo, 0 = bit-exact
	// unchanged. On a list from asEventList — whose map holds the performance's
	// rubato, which is what makes the regularized whens play back as performed —
	// this is a continuous knob from as-played to metronomic. The notes never move,
	// their clock does, so this is NOT AbstractMidiEvents.quantize, which rewrites
	// timestamps. Chainable. Cumulative: two 0.5 calls land near 0.75, so for a knob
	// blend from a kept original rather than calling again.
	quantize { |amount = 1, from, to| ^this.prMapEdit { |m| m.quantize(amount, from, to) } }

	// Straighten locally: each span blends toward the mean slope over a `window` of
	// BEATS (default a quarter of the map's extent), so jitter goes and long-range
	// shape stays.
	quantizeWindow { |amount = 1, window| ^this.prMapEdit { |m| m.quantizeWindow(amount, window) } }

	// Remove drift, keep jitter: the high-pass twin of quantizeWindow. Tempo movement
	// slower than `window` BEATS (default a quarter of the extent) is flattened; the
	// wobble on top of it stays. See AnchorMap.detrend.
	detrend { |amount = 1, window| ^this.prMapEdit { |m| m.detrend(amount, window) } }



	// Run the whole list `k` times faster (k < 1 slower), beat numbering and rubato
	// untouched. The events do not move in BEATS — their clock does — so this is the
	// list-wide sibling of setTempo, not a re-time. A flat list (no tempoMap) has
	// no clock to scale: set beatDur instead.
	scaleTempo { |k = 1, from, to, preserveTotal = false|
		^this.prMapEdit { |m| m.scaleTempo(k, from, to, preserveTotal) }
	}

	// Set a span's mean tempo without removing its internal variation. Material
	// after `to` shifts in time but keeps its tempo. Read spans from tempoMap;
	// EventList playback may also include \tempoTrack.
	setTempo { |tempo, from, to| ^this.prMapEdit { |m| m.setTempo(tempo, from, to) } }
	setBpm   { |bpm, from, to| ^this.prMapEdit { |m| m.setBpm(bpm, from, to) } }

	// The knob from "as performed" (amount 0) to "every child beat on a parent beat"
	// (amount 1) — same sense as the `align:` key on a nested \eventList event. NOT
	// what quantize does: quantize straightens toward the CHILD's own mean tempo,
	// which floats free of the parent and so drifts against it; this blends the
	// child's clock toward the PARENT's clock over the span it will occupy, so 1 is
	// exactly what followTrack: true gives and 0 is untouched playback. Use with
	// followTrack OFF — the child has to keep its own clock for this to mean
	// anything. `at` is the parent beat child beat 0 lands on (the same value the
	// nesting event's when: gets); `scale` is parent beats per child beat, for a take
	// whose marks sit at a different metric level. This is the authoring-time bake;
	// `align:` does the same blend at play time, without touching the child's map.
	// Cumulative like quantize: a second call re-blends the already-blended map, so
	// for a knob keep the pristine map and blend from it each time. The result is
	// SINGLE-PURPOSE: its anchor times embed THIS parent's tempoEnv at THIS at/scale,
	// and the coerced AnchorTempoMap carries no record of that — nest it elsewhere,
	// at a different when:, or stack the align: key on top (a double blend) and it is
	// silently wrong. Prefer the align: key unless standalone playback needs the bake.
	alignTo { |parent, at = 0, amount = 1, scale = 1|
		var env, base;
		tempoMap.isNil.if { ^this };
		env = parent.tempoEnv;
		base = parent.beatToWall(at, env);
		^this.prMapEdit { |m|
			AnchorMap(m.xs,
				m.xs.collect { |x, i|
					m.ys[i].blend(parent.beatToWall(at + (x * scale), env) - base, amount)
				},
				m.fromFrame, m.toFrame, m.extendBelow, m.extendAbove)
		}
	}

	/* Edit the clock and assign THROUGH tempoMap_ (it normalizes and drops the
	   beat->wall cache, so this must never touch the ivar). A flat list (nil map)
	   is already straight, so it is a no-op. The guard is the point: without it a
	   func that answers nil (a span op given a bad range) would store nil and the
	   list would silently go flat. An edit reshapes the clock; t0, where the take
	   was recorded, stays. */
	prMapEdit { |func|
		var edited, keep = t0;
		tempoMap.isNil.if { ^this };
		tempoMap.isKindOf(AnchorMap).not.if {
			Error("EventList: this list's clock is infinite and an edit needs anchors. "
				"Cut it first: e.tempoMap = e.tempoMap.trim(0, beats)").throw
		};
		edited = func.(tempoMap);
		edited.isKindOf(MonoMap).not.if {
			Error("EventList.prMapEdit: map edit answered %, expected a MonoMap"
				.format(edited.class)).throw
		};
		this.tempoMap_(edited);
		this.prSetT0(keep);
		^this
	}

	// Base wall-seconds elapsed across the beat interval [a, b], BEFORE any
	// \tempoTrack multiplier: the recorded tempoMap's delta if present, else flat
	// beatDur. t0 cancels in the delta, so this is offset-free (and the play-time
	// secondsAt(t) - secondsAt(from) subtraction stays identical to the old map).
	baseWallDelta { |a, b|
		tempoMap.notNil.if { ^tempoMap.timeAt(b) - tempoMap.timeAt(a) };
		^(b - a) * (beatDur ? TempoClock.default.beatDur)
	}

	// Absolute form of baseWallDelta: base wall-seconds from beat 0 to `beat`.
	// baseWallDelta(a, b) == prBaseWallAt(b) - prBaseWallAt(a); caching this at fixed
	// anchor points (prWallBase, ramp sub-grids) halves the timeAt calls per lookup.
	prBaseWallAt { |beat|
		tempoMap.notNil.if { ^tempoMap.timeAt(beat) };
		^beat * (beatDur ? TempoClock.default.beatDur)
	}

	// Pointwise compose of the \tempoTrack multiplier with the base tempo:
	//   wall(beat) = INTEGRAL over [0, beat] of baseSecPerBeat(x) * m(x) dx.
	// A flat multiplier of 1 reproduces the base map exactly; 2 plays it twice as
	// slow while preserving the base map's accel/rit SHAPE.
	// One-time integral of the tempoEnv: cumulative wall-seconds at every segment
	// boundary. Each segment's contribution (the exact trapezoid for a flat base, or
	// the sub-sampled ramp for a tempoMap base) is computed ONCE here instead of being
	// re-derived from beat 0 on every beatToWall call. O(segments) build; beatToWall is
	// then O(1) + one partial segment per event.
	prBuildWallCache { |tempoEnv|
		var levels = tempoEnv.levels, times = tempoEnv.times, curves = tempoEnv.curves;
		var cur = 0, sum = 0;
		var starts = [0], cum = [0], subs = [];
		times.size.do { |i|
			var cv = curves.isArray.if { curves.wrapAt(i) } { curves };
			var segEnd = cur + times[i];
			var contrib, sub;
			((cv != \step) and: { tempoMap.notNil } and: { times[i] > 0 }).if {
				// Ramp over a tempoMap base: cache the cumulative sub-grid so
				// beatToWall partials inside this segment are O(1), not a fresh
				// re-integration from the segment start per call (383 us/call on a
				// real guide list — dominated prepare).
				sub = this.prBuildRampSub(levels[i], levels[i + 1], cur, times[i]);
				contrib = sub[\cum].last;
			} {
				contrib = (cv == \step).if {
					levels[i] * this.baseWallDelta(cur, segEnd)
				} {
					this.prIntegrateRamp(levels[i], levels[i+1], cur, times[i], cur, segEnd)
				};
			};
			sum = sum + contrib;
			subs = subs.add(sub);
			cur = segEnd;
			starts = starts.add(cur);
			cum = cum.add(sum);
		};
		prWallEnv = tempoEnv;
		prWallStarts = starts; prWallCum = cum;
		prWallLevels = levels; prWallTimes = times; prWallCurves = curves;
		prWallSubs = subs;
		prWallBase = starts.collect { |st| this.prBaseWallAt(st) };
	}

	// Cumulative sub-sampled integral across ONE ramp segment (same ~16 steps/beat
	// scheme as prIntegrateRamp, but on a fixed grid anchored at the segment start).
	prBuildRampSub { |mA, mB, segStart, segLen|
		var k = (16 * segLen).ceil.max(1).asInteger;
		var step = segLen / k;
		var mAt = { |x| mA + ((mB - mA) * (x - segStart) / segLen) };
		var cum = [0];
		var base = [this.prBaseWallAt(segStart)];
		var sum = 0, x0 = segStart;
		k.do { |j|
			var x1 = segStart + ((j + 1) * step);
			sum = sum + (mAt.((x0 + x1) / 2) * this.baseWallDelta(x0, x1));
			cum = cum.add(sum);
			base = base.add(this.prBaseWallAt(x1));
			x0 = x1;
		};
		^(step: step, mA: mA, mB: mB, segStart: segStart, segLen: segLen, cum: cum, base: base)
	}

	// O(1) partial-ramp lookup: cached cumulative up to the last grid point at or
	// before `beat`, plus one midpoint step for the remainder. Continuous and
	// monotone; agrees with prBuildRampSub at every grid point.
	prRampSubAt { |sub, beat|
		var j = ((beat - sub[\segStart]) / sub[\step]).floor.asInteger.clip(0, sub[\cum].size - 1);
		var x0 = sub[\segStart] + (j * sub[\step]);
		var mAt = { |x| sub[\mA] + ((sub[\mB] - sub[\mA]) * (x - sub[\segStart]) / sub[\segLen]) };
		^sub[\cum][j] + ((beat > x0).if {
			mAt.((x0 + beat) / 2) * (this.prBaseWallAt(beat) - sub[\base][j])
		} { 0 })
	}

	beatToWall { |beat, tempoEnv|
		var seg, segStart, cv;
		tempoEnv.isNil.if { ^this.baseWallDelta(0, beat) };
		(prWallEnv !== tempoEnv).if { this.prBuildWallCache(tempoEnv) };
		(beat <= 0).if { ^0 };
		// Segment whose half-open span contains beat (or the flat tail past the last one).
		seg = prWallTimes.size;
		block { |break|
			prWallTimes.size.do { |k|
				(beat <= prWallStarts[k + 1]).if { seg = k; break.value };
			};
		};
		(seg < prWallTimes.size).if {
			segStart = prWallStarts[seg];
			cv = prWallCurves.isArray.if { prWallCurves.wrapAt(seg) } { prWallCurves };
			^prWallCum[seg] + (cv == \step).if {
				prWallLevels[seg] * (this.prBaseWallAt(beat) - prWallBase[seg])
			} {
				prWallSubs[seg].notNil.if {
					this.prRampSubAt(prWallSubs[seg], beat)
				} {
					this.prIntegrateRamp(
						prWallLevels[seg], prWallLevels[seg + 1],
						segStart, prWallTimes[seg], segStart, beat)
				}
			};
		};
		// Past the final boundary: flat extrapolation at the last multiplier.
		^prWallCum.last + (prWallLevels.last * (this.prBaseWallAt(beat) - prWallBase.last))
	}

	// Inverse of beatToWall: elapsed wall-seconds from beat 0 -> list beat.
	// With a tempoEnv, beatToWall clamps beats <= 0, so its inverse likewise
	// returns 0 for non-positive wall time. Tempo multipliers must stay positive
	// for the composed clock to be invertible.
	wallToBeat { |sec, tempoEnv|
		var seg, lo, hi, mid, local, cv, level, baseTarget, steps;
		tempoEnv.isNil.if {
			tempoMap.notNil.if {
				^tempoMap.beatAt(tempoMap.timeAt(0) + sec)
			};
			^sec / (beatDur ? TempoClock.default.beatDur)
		};
		(prWallEnv !== tempoEnv).if { this.prBuildWallCache(tempoEnv) };
		(sec <= 0).if { ^0 };

		// Last cumulative boundary not greater than sec (binary search).
		lo = 0; hi = prWallCum.size - 1;
		while { lo < hi } {
			mid = ((lo + hi + 1) / 2).floor.asInteger;
			(prWallCum[mid] <= sec).if { lo = mid } { hi = mid - 1 };
		};
		seg = lo;
		local = sec - prWallCum[seg];

		// Past the final boundary: the final multiplier is held constant.
		(seg >= prWallTimes.size).if {
			level = prWallLevels.last;
			(level <= 0).if { Error("EventList.wallToBeat: tempo multiplier must be positive").throw };
			baseTarget = prWallBase.last + (local / level);
			tempoMap.notNil.if { ^tempoMap.beatAt(baseTarget) };
			^prWallStarts.last + (local / (level * (beatDur ? TempoClock.default.beatDur)))
		};

		cv = prWallCurves.isArray.if { prWallCurves.wrapAt(seg) } { prWallCurves };
		(cv == \step).if {
			level = prWallLevels[seg];
			(level <= 0).if { Error("EventList.wallToBeat: tempo multiplier must be positive").throw };
			baseTarget = prWallBase[seg] + (local / level);
			tempoMap.notNil.if { ^tempoMap.beatAt(baseTarget) };
			^prWallStarts[seg] + (local / (level * (beatDur ? TempoClock.default.beatDur)))
		};

		// A linear multiplier over a flat base has an exact quadratic inverse.
		tempoMap.isNil.if {
			var mA = prWallLevels[seg], mB = prWallLevels[seg + 1];
			var len = prWallTimes[seg], slope = (mB - mA) / len;
			var baseDur = beatDur ? TempoClock.default.beatDur, x;
			(mA.min(mB) <= 0).if { Error("EventList.wallToBeat: tempo multiplier must be positive").throw };
			x = (slope.abs < 1e-12).if {
				local / (baseDur * mA)
			} {
				// max(0): the discriminant is mB^2 at the segment end in exact
				// arithmetic, so float rounding can only dip it epsilon-negative.
				((mA.neg) + ((mA.squared + (2 * slope * local / baseDur)).max(0).sqrt)) / slope
			};
			^prWallStarts[seg] + x
		};

		// tempoMap x ramp uses the same cached approximation as beatToWall;
		// bisection therefore round-trips that approximation, not a second integral.
		(prWallLevels[seg].min(prWallLevels[seg + 1]) <= 0).if {
			Error("EventList.wallToBeat: tempo multiplier must be positive").throw
		};
		lo = prWallStarts[seg]; hi = prWallStarts[seg + 1];
		steps = 0;
		// Early exit at 1e-10 beats; the step cap bounds the loop when lo/hi are
		// large enough that adjacent floats sit further apart than the tolerance.
		while { ((hi - lo) > 1e-10) and: { steps < 60 } } {
			mid = (lo + hi) / 2;
			(this.beatToWall(mid, tempoEnv) < sec).if { lo = mid } { hi = mid };
			steps = steps + 1;
		};
		^(lo + hi) / 2
	}

	// INTEGRAL over [a, b] of m(x) * baseSecPerBeat(x) dx, where m ramps linearly
	// from mA (at segStart) to mB (at segStart + segLen). With a flat base this is
	// the exact trapezoid in m; a nonlinear tempoMap base is sub-sampled (~16
	// steps/beat, m read at segment midpoints) since m * nonlinear-base has no
	// closed form.
	prIntegrateRamp { |mA, mB, segStart, segLen, a, b|
		var k, x0, sum = 0;
		var mAt = { |x| mA + ((mB - mA) * (x - segStart) / segLen) };
		tempoMap.isNil.if {
			^(mAt.(a) + mAt.(b)) / 2 * this.baseWallDelta(a, b)
		};
		k = (16 * (b - a)).ceil max: 1;
		x0 = a;
		k.do { |j|
			var x1 = a + ((b - a) * (j + 1) / k);
			sum = sum + (mAt.((x0 + x1) / 2) * this.baseWallDelta(x0, x1));
			x0 = x1;
		};
		^sum
	}

	/* The beat play(fromSection:) anchors to — the `when` of the add that OPENED
	   `key`, or nil. Exposed because the span tempo edits all take BEATS. */
	sectionBeat { |key|
		^events.detect { |e| e[\section] == key } !? { |e| e[\when] ? 0 }
	}

	/* [startBeat, endBeat] for `key`, to splat: f.setBpm(96, *f.sectionSpan(\x)).
	   End is where a DIFFERENT section opens — the scan must test `!= key`, since a
	   section built from several adds (layers, or an again: true continuation)
	   repeats its own label and a non-nil test would end it on its second add. Only
	   an INHERITED label stays grouping state. A recurring key resolves to its FIRST
	   opening, as play(fromSection:) does; a final section runs to env[\nextWhen]. */
	sectionSpan { |key|
		var i, next, end;
		i = events.detectIndex { |e| e[\section] == key };
		i ?? { ^nil };
		/* (a..b) counts DOWN when a > b, so the LAST section — where i + 1 is past
		   the end — would otherwise scan backwards over the whole list and end the
		   section at some earlier label. Guard, don't rely on an empty range. */
		((i + 1) < events.size).if {
			next = (i + 1 .. events.size - 1).detect { |j|
				var s = events[j][\section];
				s.notNil and: { s != key }
			}
		};
		end = next.notNil.if { events[next][\when] ? 0 } {
			(env ?? { Event.new })[\nextWhen] ? 0
		};
		^[events[i][\when] ? 0, end]
	}

	/* Section names in opening order. Deduped against the PREVIOUS name only: a
	   section spread over several adds repeats its label (see sectionSpan), but a
	   form that genuinely returns to a name must still show it twice. */
	sectionNames {
		var out = List[];
		events.do { |e|
			var s = e[\section];
			(s.notNil and: { s != out.last }).if { out.add(s) }
		};
		^out.asArray
	}

	// `to` (nil = play to the end) upper-bounds playback to the half-open beat
	// window [from, to) in THIS list's frame — the counterpart to `from`. It is
	// absolute (not shifted by fromEvent/fromSection). Reached from \eventList via
	// end:. Ignored on the playFn override path.
	//
	// `dur` is the same bound stated as a LENGTH from wherever playback actually
	// starts, so it composes with fromEvent/fromSection where absolute `to` cannot:
	// play(fromSection: \verse2, dur: 24) is that section's first 24 beats without
	// the caller having to know its start beat. It resolves once `from` is final;
	// `to` wins if both are given, since it is the more specific statement.
	play { |from, fromEvent, fromSection, to, ctx, dur, solo, mute, with|
		#from, fromSection = EventList.prApplyCursor(from, fromEvent, fromSection);
		/* with: is the SAME authoring surface as section(with:) and add(with:) — one word
		   for "bind these names for everything this reaches". Here it seeds the outer
		   scope for the whole playback: every event's callbacks and lazy values read the
		   bundle as ~key. It stacks in FRONT of any outer the caller's ctx already carried
		   and BEHIND every nested with:, so a play-level value is a default that a
		   section's own with: overrides — the same near-wins-over-far rule prNestCtx uses
		   on the way down. Without this, play was the one insertion point that made you
		   spell the plumbing (ctx: (outer: ...)) instead. */
		with !? {
			var base = ctx ?? { Event.new };
			ctx = base.copy;
			ctx[\outer] = EventList.prStackOuter(with, base[\outer]);
		};
		/* solo:/mute: here narrow THIS playback only — they are stacked onto the
		   nesting ctx, never written to the list, so the list's own solo_/mute_ state
		   is untouched and a second play() is unfiltered again. Like every other
		   narrowing they can only subtract: an event still has to pass the list's own
		   filter first (shouldPlay). Ignored on the playFn override path, as ctx is. */
		ctx = EventList.prNarrowCtx(ctx, solo, mute);
		fromEvent !? {
			var ev = events[fromEvent];
			ev.notNil.if { from = (ev[\when] ? 0) + from }
		};
		/* Anchor to a named section: `from` becomes an offset into it. Only an
		   explicitly named \section reaches the event (an inherited one is grouping
		   state, never written), so this finds the add that OPENED the section — the
		   right anchor, since its layers share that start beat. */
		fromSection !? {
			var hit = events.detect { |e| e[\section] == fromSection };
			hit.notNil.if { from = (hit[\when] ? 0) + from } {
				"EventList.play: no section % in %".format(fromSection, name ? this).warn
			}
		};
		dur !? {
			to.notNil.if {
				"EventList.play: to: (%) and dur: (%) both given — using to:"
					.format(to, dur).warn
			} {
				to = from + dur
			}
		};
		voiceSpace.notNil.if {
			// No tempoMap on a VoiceSpace list => base of 1 s/beat, so \tempoTrack values
			// read as absolute s/beat (identity = 1), matching pre-delegation behavior.
			beatDur ?? { this.beatDur_(1) };
			^this.prPlayPrepared(from, to, ctx)
		};
		playFn.notNil.if { ^playFn.(this, from) };
		^this.prPlayPrepared(from, to, ctx)
	}

	// §10c: prepare (all language/allocation work, synchronous, before the epoch) then
	// fire (schedule lightweight sends).
	//
	// leadTime is the prepare BUDGET, and the point of setting it is DETERMINISM (same
	// idea as server latency: fix the wait, don't minimize it): with leadTime set, the
	// first sound lands exactly leadTime + latency after the play call — choose it
	// slightly above this list's prepare cost. Only if prepare OVERRUNS the budget does
	// the epoch slide (with a warning), because sliding beats a late storm. leadTime
	// nil = adaptive: start as soon as safely possible (prepare-end + latency + pad),
	// minimal but not deterministic.
	//
	// Timing MUST be measured with Main.elapsedTime (physical), NOT SystemClock.seconds:
	// that is the calling THREAD's logical time, frozen for the whole of a synchronous
	// evaluation — prepare cost reads as zero against it, and an epoch anchored to it
	// sits Δ (eval lag + prepare cost) in the physical past. Bundles are stamped from
	// logical time + latency, so every send then leaves with only latency - Δ of real
	// headroom → server "late" storms whenever Δ > latency. (Found live 2026-07-06:
	// lates until leadTime ≈ latency + Δ, misread as "2x latency".)
	prPlayPrepared { |from = 0, to, ctx|
		var lat = Server.default.latency ? 0.2;
		// The epoch anchors to LOGICAL time (thisThread.seconds), like everything else
		// scheduled in sclang — so events co-evaluated with .play line up with the list
		// by construction: (lag: leadTime).play sounds exactly on the list's first
		// beat, no matter how much eval work preceded .play in the same block (that
		// work is exactly what broke the alignment when the epoch anchored to physical
		// time). The overrun check below still guards against PHYSICAL time, so the
		// budget must cover logical-drift + prepare; it warns + slides when it doesn't.
		var t0 = thisThread.seconds;
		var epoch = t0 + (leadTime ? 0) + lat;
		// Select once; prepare reuses both the events and the env built from them
		// instead of re-running the scoped/shouldPlay selection.
		var evts = this.prPlayEvents(ctx);
		var tempoEnv = this.tempoEnv(evts);
		var sched = this.prepare(epoch, from, to: to, tempoEnv: tempoEnv, evts: evts,
			ctx: ctx);
		// Sends fire `lat` early (they self-bundle at +lat), so the real deadline for
		// the FIRST entry is epoch - lat = t0 + leadTime.
		var d = (Main.elapsedTime + 0.02) - (epoch - lat);
		(d > 0).if {
			(leadTime.notNil and: { leadTime > 0 }).if {
				"EventList.play: eval drift + prepare (%s) overran leadTime (%s) — starting %s late"
					.format((Main.elapsedTime - t0).round(0.001), leadTime, d.round(0.001)).warn
			};
			epoch = epoch + d;
			sched.do { |i| i[\time] = i[\time] + d };
		};
		// Absolute transport time at which `from` sounds, plus the exact composed
		// tempo environment used to prepare this playback. Recording/capture code can
		// subtract seconds, add beatToWall(from), then call wallToBeat without
		// reconstructing mutable playback state. Deliberately NOT cleared by stop or
		// invalidated by later list mutation: the snapshot describes what the recorded
		// take actually heard, so capture-after-stop (or after a re-quantize) must
		// keep using it, not the list's current state.
		// list: a detached clock snapshot — beatToWall/wallToBeat on the LIVE list
		// read tempoMap/beatDur, so a later destructive quantize would otherwise
		// silently re-time captures against a clock the take never heard.
		lastPlayEpoch = (seconds: epoch, fromBeat: from, tempoEnv: tempoEnv,
			list: this.prClockSnapshot);
		// Publish for MIDIItem.record to snapshot: a take recorded now is overdubbing
		// against THIS playthrough. Survives stop (the take keeps its own copy).
		currentPlayEpoch = lastPlayEpoch;
		// A nested own-tempo child inserted before `from` can produce pre-epoch entries.
		// Exact wallToBeat trimming is not wired into nested preparation yet; drop them
		// rather than firing a burst at start.
		sched = sched.reject { |i| i[\time] < (epoch - 0.001) };
		this.fire(sched);
		^this
	}

	// §10a: resolve this list — and any nested \eventList events — into a flat schedule
	// of (time: absWallSeconds, send: {}, label:) entries against a shared epoch.
	// `place` answers "what absolute wall-second does a beat in THIS list's frame land
	// on?"; top-level lists get the default, nested lists get one from prExpandList.
	// `seen` guards cyclic nesting.
	prepare { |epoch, from = 0, place, seen, to, tempoEnv, evts, ctx, wallAt|
		var sched = List[];
		var fromWall, playable, monoStates = IdentityDictionary.new;
		seen = seen ?? { IdentitySet[] };
		seen.includes(this).if {
			"EventList.prepare: cyclic \\eventList nesting at % — skipped".format(name).warn;
			^sched
		};
		evts     = evts ?? { this.prPlayEvents(ctx) };
		tempoEnv = tempoEnv ?? { this.tempoEnv(evts) };
		fromWall = this.beatToWall(from, tempoEnv);
		place    = place ?? { { |beat| epoch + (this.beatToWall(beat, tempoEnv) - fromWall) } };
		/* The same placement WITHOUT the epoch, threaded in parallel so a nested
		   pushDurs composes up the chain (rate, groove, every ancestor's map) while
		   staying a pure function of the score — see prPushDurs. */
		wallAt   = wallAt ?? { { |beat| this.beatToWall(beat, tempoEnv) } };
		playable = voiceSpace.notNil.if {
			evts.reject { |e| (e[\type] ? \keyFrame) == \keyFrame }
		} { evts };
		EventList.prArmForPlay(playable);
		playable.do { |ev|
			ev[\tempoTrack].isNil.if {
				(ev[\type] == \eventList).if {
					sched.addAll(this.prExpandList(ev, epoch, place, from, seen, ctx,
						wallAt))
				} {
					sched.addAll(this.prEmit(ev, place, tempoEnv, from, monoStates))
				}
			}
		};
		voiceSpace !? {
			sched.addAll(voiceSpace.prepareVoices(this, epoch, from, place, evts, tempoEnv))
		};
		// Half-open upper bound: drop everything at/after beat `to`. Done in the WALL
		// domain (place is monotonic in beat, so time >= place.(to) iff beat >= to) so
		// one filter covers every branch — discrete, mi2/audioItem follow, voices — and
		// applies per-list, so a nested child trims to its own end: in its own frame.
		// Mono nodes whose natural release fell outside the window still need an off
		// AT the boundary; append it after the half-open filter. Schedule entries carry
		// their state, so this also closes a mono run prepared by a nested child.
		to !? {
			var toWall = place.(to);
			var kept = List[];
			var cutoffStates = IdentitySet.new;
			sched.do { |item|
				(item[\time] < (toWall - 0.001)).if {
					kept.add(item);
					item[\monoState] !? { |state| cutoffStates.add(state) }
				}
			};
			cutoffStates.do { |state|
				kept.add((time: toWall, send: state[\off], label: \monoCutoff,
					monoState: state))
			};
			sched = kept;
		};
		^sched
	}

	// The filtered (scoped + shouldPlay) events exactly as play/prepare uses them.
	prPlayEvents { |ctx|
		^this.resolvedEvents(nil, ctx !? { |c| c[\outer] })
			.select { |e| this.shouldPlay(e, ctx) }
	}
	// tempoEnv as play/prepare will actually use it: derived from the filtered
	// events, so it matches what sounds — which is why the context reaches here too:
	// muting a \tempoTrack-bearing voice must change the child's clock the same way
	// it does at top level.
	prPlayTempoEnv { |ctx|
		^this.tempoEnv(this.prPlayEvents(ctx))
	}

	// §10b: expand a nested \eventList event into schedule entries. followTrack: true
	// reinterprets child beats in the PARENT frame (the child rides the parent's
	// tempoTrack — same convention as \mi2 followTrack); otherwise the child keeps its
	// own beat->wall map, shifted so child beat `start` lands at the parent's wall time
	// for `when`. rate = tempo/stretch scales child beats per parent beat.
	prExpandList { |ev, epoch, place, from = 0, seen, ctx, wallAt|
		var child = ev[\eventList].isKindOf(EventList).if { ev[\eventList] } { EventList.at(ev[\eventList]) };
		var b0    = ev[\when] ? 0;
		var range = EventList.listRange(ev);
		var cFrom = range[0];
		var cTo   = range[1];  // child-frame half-open end (nil = to child's end)
		var rate  = (ev[\tempo] ? 1) / (ev[\stretch] ? 1);
		// groove: a Groove (beat->beat) applied in the CHILD's beat frame, before the
		// conversion to parent beats — so the child swings on its own subdivisions
		// while the parent's tempo map still governs the wall placement.
		var groove = ev[\groove];
		var gAt = groove.notNil.if({ { |b| groove.mapBeat(b) } }, { { |b| b } });
		// align: 0..1 — 1 is followTrack: true (child beats ARE parent beats), 0 is
		// followTrack absent (child plays its own performed seconds), in between a
		// blend of the two. Present => it decides, and followTrack is redundant.
		var align = ev[\align];
		// solo:/mute: narrow the CHILD for this insertion only; with: (plus this
		// list's env) becomes the outer environment its lazy values read.
		var childCtx = EventList.prNestCtx(ev, this, ctx);
		var childPlace, childSeen, refG, childWallAt;
		child.isNil.if {
			"EventList.prepare: no list named %".format(ev[\eventList]).warn;
			^List[]
		};
		childSeen = (seen ?? { IdentitySet[] }).copy;
		childSeen.add(this);
		align.notNil.if { ^this.prExpandBlended(ev, epoch, place, from, childSeen,
			child, b0, cFrom, cTo, rate, gAt, align, childCtx, wallAt) };
		((ev[\followTrack] ? false) != false).if {
			(ev[\followTrack] == true).not.if {
				"EventList.prepare: followTrack:% on nested \\eventList — source-map values only apply to \\mi2; following track".format(ev[\followTrack]).warn
			};
			// Trim like \mi2: playing the parent from past the insert point starts
			// partway INTO the child. The cut is a GROOVED child beat, so `from`
			// resolves through the inverse — else a mid-list start lands on the wrong
			// child beat and every note after it skews.
			refG = gAt.(cFrom);
			(from > b0).if {
				var cut = refG + ((from - b0) * rate);
				cFrom = groove.notNil.if({ groove.unmapBeat(cut) }, { cut });
				refG = cut;
				b0 = from;
			};
			childPlace  = { |cBeat| place.(b0 + ((gAt.(cBeat) - refG) / rate)) };
			childWallAt = { |cBeat| wallAt.(b0 + ((gAt.(cBeat) - refG) / rate)) };
		} {
			var cEnv = child.prPlayTempoEnv(childCtx);
			var anchor, anchorW, cFromWall;
			// Own-tempo child inserted before `from`: it has already played the wall
			// seconds between its insert point and `from`, so start it that far in.
			// Untrimmed, the whole child was placed before the epoch and fire sent
			// every past entry at once (e.g. all of a nested \both on play(27)).
			(from > b0).if {
				var elapsed = wallAt.(from) - wallAt.(b0);
				var cut = child.wallToBeat(child.beatToWall(gAt.(cFrom), cEnv) + elapsed, cEnv);
				cFrom = groove.notNil.if({ groove.unmapBeat(cut) }, { cut });
				b0 = from;
				(cTo.notNil and: { cFrom >= cTo }).if { ^List[] };
			};
			anchor = place.(b0);
			anchorW = wallAt.(b0);
			cFromWall = child.beatToWall(gAt.(cFrom), cEnv);
			childPlace  = { |cBeat| anchor + (child.beatToWall(gAt.(cBeat), cEnv) - cFromWall) };
			childWallAt = { |cBeat| anchorW + (child.beatToWall(gAt.(cBeat), cEnv) - cFromWall) };
		};
		childCtx = this.prPushDurs(ev, child, childWallAt, childCtx);
		^child.prepare(epoch, cFrom, childPlace, childSeen, cTo, ctx: childCtx,
			wallAt: childWallAt)
	}

	/*
	 Publish the child's `durs:` rhythms as second spans on the clock it will
	 actually play on, so a nested take does not have to be told. Default is
	 followTrack's own value: under followTrack the child rides the parent and its
	 own ~secsFor is the wrong clock; without it childPlace IS the child's clock, so
	 pushing would only recompute what pushedDurs already falls back to. pushDurs:
	 overrides either way.

	 The mapping function must be EPOCH-FREE, which is why this takes pushAt rather
	 than childPlace. childPlace answers epoch + relative, and adding a small number
	 to a large one loses low bits that mapDeltasFrom's deltas cannot recover — the
	 error tracks epoch magnitude (~7e-11 at epoch 1e6). thisThread.seconds climbs,
	 so every play would hand SynthVVST slightly different durs, move calcCacheKey
	 and re-render the take. pushAt composes rate, groove and the governing map with
	 no epoch in it, so the durs are a pure function of the score.

	 Stacked BEHIND the existing outer, so an explicit with: still wins.
	*/
	prPushDurs { |ev, child, pushAt, childCtx|
		var out, on = ev[\pushDurs] ?? { (ev[\followTrack] ? false) != false };
		(on == false).if { ^childCtx };
		// No clock: push nothing, let pushedDurs use its own ~secsFor.
		pushAt ?? { ^childCtx };
		child.events.do { |cev|
			var name = cev[\name];
			(name.notNil and: { cev[\durs].notNil }).if {
				var w = cev[\when] ? 0;
				var durs = EventList.prDursFor(cev[\durs], w, pushAt);
				durs.notNil.if { out = EventList.prPutPushed(out ? Event.new, name, w, durs) }
			}
		};
		out ?? { ^childCtx };
		childCtx = (childCtx ? Event.new).copy;
		childCtx[\outer] = EventList.prStackOuter(
			childCtx[\outer], Event.new.put(EventList.prDursKey, out));
		^childCtx
	}

	// The `align:` blend. Both endpoint placements answer WALL times and both are
	// monotone in child beat, so their blend is too — which is what makes it safe to
	// invert below. At align 1 and 0 the expression reduces exactly to prExpandList's
	// two branches, so those stay the reference. Nothing is mutated: unlike alignTo,
	// the child's tempoMap is untouched, so replays and nesting stay repeatable.
	// The mid-list cut has no closed form here (the blend mixes two beat axes), so it
	// is bisected — same move as Groove's inverse and wallToBeat's subsampled case.
	prExpandBlended { |ev, epoch, place, from, childSeen, child, b0, cFrom, cTo, rate, gAt, align, ctx, wallAt|
		var cEnv      = child.prPlayTempoEnv(ctx);
		var anchor    = place.(b0);
		var anchorW   = wallAt.(b0);
		var refG      = gAt.(cFrom);
		var cFromWall = child.beatToWall(refG, cEnv);
		var childPlace = { |cBeat|
			(anchor + (child.beatToWall(gAt.(cBeat), cEnv) - cFromWall))
				.blend(place.(b0 + ((gAt.(cBeat) - refG) / rate)), align)
		};
		var childWallAt = { |cBeat|
			(anchorW + (child.beatToWall(gAt.(cBeat), cEnv) - cFromWall))
				.blend(wallAt.(b0 + ((gAt.(cBeat) - refG) / rate)), align)
		};
		(((ev[\followTrack] ? false) != false) and: { align != 1 }).if {
			"EventList.prepare: align:% on a nested \\eventList overrides followTrack"
				.format(align).warn
		};
		(from > b0).if { cFrom = this.prBisectBeat(childPlace, place.(from), cFrom) };
		^child.prepare(epoch, cFrom, childPlace, childSeen, cTo, ctx: ctx,
			wallAt: childWallAt)
	}

	// child beat whose placement reaches targetWall, never below `lo`. Bracket by
	// doubling, then halve; the placement is monotone, so this converges.
	prBisectBeat { |placeFn, targetWall, lo|
		var hi = lo + 1, span = 1;
		(placeFn.(lo) >= targetWall).if { ^lo };
		while { placeFn.(hi) < targetWall and: { span < 1e6 } } {
			span = span * 2;
			hi = lo + span
		};
		(placeFn.(hi) < targetWall).if {
			"EventList.prBisectBeat: target wall never reached — child ends before the cut; nothing will play".warn;
			^hi
		};
		64.do {
			var mid = (lo + hi) * 0.5;
			(placeFn.(mid) < targetWall).if { lo = mid } { hi = mid }
		};
		^(lo + hi) * 0.5
	}

	/* The ONE reading of the follow keys, shared by \mi2 and \audioItem: where does
	   each of the take's notes get its beat? followTrack: answers it —
	     absent / false          nil: sealed (recorded speed, no following)
	     \auto (or true)         the take's marks (MIDI: its saved selection),
	                             else its record stamp, else \list
	     \selection (\marks)     the take's saved selection (its marked beats): the
	                             newest, or selection: N (MIDI: player.selection(N))
	     \stamp                  the clock the take was recorded against
	     \list                   this list's live clock (recorded speed under map
	                             edits; follows \tempoTrack only)
	     a Number                flat, that many seconds per beat (\flat == 1)
	     a map / a Function      that map (a Function answers one)
	   Legacy spellings still work, win over followTrack, and warn once per session:
	   sourceTempoMap: X, sourceBeatDur: d, and \eventList — which meant \auto on
	   followTrack but \list on sourceTempoMap.
	   Each medium resolves the answer against its own take (prEmitMi2Follow,
	   AudioItem.prResolveSourceMap). Only list playback follows — a direct .play
	   stays sealed. */
	*followSource { |ev|
		var sm = ev[\sourceTempoMap], bd = ev[\sourceBeatDur];
		sm.notNil.if {
			this.prLegacyKey(\sourceTempoMap);
			bd.notNil.if { this.prLegacyKey(\sourceBeatDur) };
			(sm == \flat).if { ^bd ? 1 };
			(sm == \eventList).if {
				this.prLegacyKey(\sourceTempoMapEventList, "sourceTempoMap: \\eventList is deprecated — use followTrack: \\list");
				^\list
			};
			^this.prFollowValue(sm)
		};
		bd.notNil.if { this.prLegacyKey(\sourceBeatDur); ^bd };
		(ev[\followTrack] == \eventList).if {
			this.prLegacyKey(\followTrackEventList, "followTrack: \\eventList is deprecated — use followTrack: \\auto");
			^\auto
		};
		^this.prFollowValue(ev[\followTrack])
	}
	/* Which part of a nested child list plays, in CHILD beats: fromBeat:/toBeat:
	   (half-open; toBeat nil = to the child's end) — the same keys \audioItem and
	   \mi2 use for their source beats. start:/end: are the old names (start: now
	   means file seconds on \audioItem only) — read, warn once. ^[from, to] */
	*listRange { |ev|
		var f = ev[\fromBeat] ?? {
			ev[\start] !? { |v|
				this.prLegacyKey(\nestedStart, "start:/end: on a nested \\eventList are deprecated — use fromBeat:/toBeat:");
				v
			}
		} ? 0;
		var t = ev[\toBeat] ?? {
			ev[\end] !? { |v|
				this.prLegacyKey(\nestedStart, "start:/end: on a nested \\eventList are deprecated — use fromBeat:/toBeat:");
				v
			}
		};
		^[f, t]
	}
	/* A range without a follow request: fromBeat:/toBeat: with no followTrack source
	   and no align:. The range is in the take's beats, so a source (\auto) is still
	   needed to find it, but the timing stays as recorded — align: 0. followTrack
	   alone decides whether the take follows the list. */
	*rangeOnly { |ev|
		^(ev[\fromBeat].notNil or: { ev[\toBeat].notNil })
			and: { ev[\align].isNil }
			and: { this.followSource(ev).isNil }
	}
	*prFollowValue { |v|
		^case
		{ v.isNil or: { v == false } } { nil }
		{ (v == true) or: { v == \auto } } { \auto }
		{ v == \flat } { 1 }
		{ v == \selection } { \marks }
		{ v }
	}
	*prLegacyKey { |key, msg|
		legacyWarned = legacyWarned ?? { IdentitySet[] };
		legacyWarned.includes(key).not.if {
			legacyWarned.add(key);
			("EventList: " ++ (msg ?? { "% is deprecated — put the source in followTrack: (see EventList.followSource)".format(key) })).warn
		}
	}

	// Item-frame accessors for a per-event source map (sourceTempoMap: <map>):
	// itemBeat/itemSec are relative to the map's domain starts, so a selection map
	// built from the take lines up with the player's own timestamps.
	prSrcTimeAt { |map, itemBeat|
		^map.timeAt(map.beatDomain.first + itemBeat) - map.timeDomain.first
	}
	prSrcBeatAt { |map, itemSec|
		^map.beatAt(map.timeDomain.first + itemSec) - map.beatDomain.first
	}

	// Route a \audioItemTempoFollow event, or a \audioItem carrying followTrack,
	// to the tempo-follow builders. record: true only means record when ARMED —
	// recording stays on the sealed \audioItem path, but unarmed the event is
	// playback intent and follows (the rapid record/play toggle: leave record:
	// true in the event, flip AudioItem.armed). The warning is a deliberate
	// reminder that the item will record on the next armed play. Armed is
	// sampled at prepare time, not mid-playback.
	// One type, \audioItem: \audioItemTempoFollow is its alias with followTrack:
	// \eventList. Any timing key (sourceTempoMap:, sourceBeatDur:, selection:,
	// fromBeat:, toBeat:) implies following too — the sealed path cannot honour them.
	// \mi2 that must go through prEmitMi2Follow (follow source or a range/align key)
	// rather than the sealed event type, which ignores followTrack/fromBeat/toBeat.
	// Shared by prepare and preview so both honour the same keys.
	/* Warm up whatever an event will send to before anything is sent: any value
	   answering armForPlay (FxBus — see FxBus.sc) found in the events, their nested
	   Events and Arrays (params:, .p arrays), and a take's per-note params
	   (player.setParams bakes them into midiEvents). Done in prepare, outside the
	   timestamped note bundles, so a fresh synth is started up front rather than
	   folded into the first note's bundle. Duck-typed: EventList names no class.
	   Skipped without a running server — the send-time fallback handles that, and
	   headless tests stay pure language. Arms everything playable, including an
	   event that sounds late in the list. */
	*prArmForPlay { |items|
		var seen, walk;
		Server.default.serverRunning.not.if { ^this };
		seen = IdentitySet[];
		walk = { |v, depth|
			(depth < 6 and: { v.notNil } and: { seen.includes(v).not }).if {
				case
				{ v.respondsTo(\armForPlay) } { seen.add(v); v.armForPlay }
				{ v.isKindOf(Dictionary) } { seen.add(v); v.do { |x| walk.(x, depth + 1) } }
				{ v.isKindOf(SequenceableCollection)
					and: { v.isString.not } and: { v.isKindOf(RawArray).not } } {
					seen.add(v); v.do { |x| walk.(x, depth + 1) }
				}
				{ v.respondsTo(\midiEvents) } {
					seen.add(v);
					v.midiEvents.do { |e| e[\params] !? { |p| walk.(p, depth + 1) } }
				}
			}
		};
		items.do { |ev| walk.(ev, 0) }
	}

	prIsMi2Follow { |ev|
		^(ev[\type] == \mi2) and: {
			EventList.followSource(ev).notNil
			or: { [\fromBeat, \toBeat, \align].any { |k| ev[k].notNil } }
		} and: {
			((ev[\record] ? false) != true) or: {
				MIDIItem.armed.not.if {
					"MIDIItem %: not armed — following track; will record if armed"
						.format(ev[\name]).warn;
					true
				} { false }
			}
		}
	}

	// do the event's keys ask for tempo-follow playback, whatever record: says
	prHasAudioFollowKeys { |ev|
		^(ev[\type] == \audioItemTempoFollow) or: {
			(ev[\type] == \audioItem)
			and: { EventList.followSource(ev).notNil
				or: { AudioItem.stretchMode(ev) == \notes }
				or: { AudioItem.timingKeys.any { |k| ev[k].notNil } } }
		}
	}

	/* [wall offset from `from`, send] pairs for a tempo-follow audio event: the take
	   and/or the live input, as its monitor: asks (AudioItem.monitorPlan). */
	prAudioFollowActions { |ev, tempoEnv, from = 0, wallAt|
		var plan = AudioItem.monitorPlan(ev);
		var actions = List[];
		plan[\input].if {
			var place = wallAt ?? { { |beat| this.beatToWall(beat, tempoEnv) } };
			var when = ev[\when] ? 0;
			var start = when.max(from);
			var dur = ev[\dur] !? { |d| place.(when + d) - place.(start) };
			(dur.isNil or: { dur > 0 }).if {
				actions.add([place.(start) - place.(from), {
					AudioItem.monitor(AudioItem.eventItemName(ev), ev[\in], ev[\out],
						ev[\numChannels] ? 1, dur)
				}])
			}
		};
		plan[\item].if { actions.addAll(this.prAudioFollowTakeActions(ev, tempoEnv, from, wallAt)) };
		^actions
	}

	prAudioFollowTakeActions { |ev, tempoEnv, from = 0, wallAt|
		^switch(AudioItem.stretchMode(ev),
			\env, { AudioItem.tempoFollowEnvActions(ev, this, tempoEnv, from, wallAt) },
			\notes, { AudioItem.tempoFollowNoteActions(ev, this, tempoEnv, from, wallAt) },
			{ AudioItem.tempoFollowActions(ev, this, tempoEnv, from, wallAt) })
	}

	/* An armed recording of a follow event goes through the sealed \audioItem type,
	   which cannot follow. If its monitor: also wants the old take, that take comes
	   from the follow builders and the sealed event keeps only the input.
	   ^[event to play sealed, follow pairs] */
	prSplitArmedFollow { |ev, tempoEnv, from = 0, wallAt|
		var plan = AudioItem.monitorPlan(ev), sealed;
		(plan[\record] and: { plan[\item] } and: { this.prHasAudioFollowKeys(ev) }).not.if {
			^[ev, #[]]
		};
		sealed = ev.copy;
		sealed[\monitor] = plan[\input].if { \input } { false };
		^[sealed, this.prAudioFollowTakeActions(ev, tempoEnv, from, wallAt)]
	}

	prIsAudioFollow { |ev|
		^(ev[\type] == \audioItemTempoFollow) or: {
			this.prHasAudioFollowKeys(ev)
			and: {
				((ev[\record] ? false) != true) or: {
					AudioItem.armed.not.if {
						"AudioItem %: not armed — following track; will record if armed"
							.format(AudioItem.eventItemName(ev)).warn;
						true
					} { false }
				}
			}
		}
	}

	// Detached copy of this list's base clock — an EventList carrying only
	// tempoMap/beatDur, so later mutations of the live list (in-place durs_/beats_
	// included: hence deepCopy, a shallow copy would share the beats/durs arrays)
	// can't rewrite history. Used by prRecordStamp and lastPlayEpoch.
	//
	// A "wild" list — EventList.new, never given a clock — has BOTH tempoMap and
	// beatDur nil. Copying that nil through made the snapshot a promise to resolve
	// later, not a snapshot: baseWallDelta/prBaseWallAt fall back to
	// TempoClock.default.beatDur, which they read at PLAYBACK time. The same take
	// then played at one rate in the session it was cut in and another after
	// TempoClock.default.tempo moved (or after a restart, where the disk stamp —
	// sampled at write time by TakeArchive.prStampAnchors — already had it
	// right). Freeze the default here instead, so the snapshot answers the clock
	// that was actually heard. Only when there is no tempoMap: with a map, beatDur
	// is unused and a fabricated one would be misleading.
	prClockSnapshot {
		var snap = EventList.new;
		snap.tempoMap = tempoMap.deepCopy;
		snap.prSetT0(t0);
		snap.beatDur = beatDur ?? { tempoMap.isNil.if { TempoClock.default.beatDur } };
		^snap
	}

	// §9a step 2 (in-memory): snapshot of the clock a record: true \audioItem is
	// about to record against — a detached EventList carrying copies of this
	// list's tempoMap/beatDur plus the composed tempoEnv, so later mutations
	// (e.g. a destructive quantize swapping tempoMap) can't rewrite history.
	// latency/lag are captured for future record-onset compensation (roadmap);
	// persisted sidecar storage is future work (retune-project.md §2e schema).
	prRecordStamp { |ev, tempoEnv|
		^(
			list: this.prClockSnapshot,
			tempoEnv: tempoEnv.copy,
			when: ev[\when] ? 0,
			start: AudioItem.startSec(ev),
			latency: ev[\latency] ? Server.default.latency,
			lag: ev[\lag] ? 0,
			// measured device round trip at record time (\raw convention):
			// stamp-based playback reads the file this much later
			roundTrip: AudioItem.roundTripLatency,
			latencyConvention: \raw
		)
	}

	// Per-type schedule builders (§10a). Sends must stay lightweight: everything
	// expensive (warping, file reads, env math) happens here, at prepare time.
	prEmit { |ev, place, tempoEnv, from = 0, monoStates|
		var out = List[];
		ev[\eventListMonoRun].notNil.if {
			^this.prEmitMono(ev, place, from, monoStates)
		};
		this.prIsAudioFollow(ev).if {
			var fromAbs = place.(from);
			this.prAudioFollowActions(ev, tempoEnv, from, place).do { |pair|
				out.add((time: fromAbs + pair[0], send: pair[1], label: \audioItemTempoFollow))
			};
			^out
		};
		// mirrors prIsAudioFollow: record: true + armed must stay on the sealed
		// \mi2 path (the event type does the recording — the follow path flattens
		// events at prepare time and never runs it); unarmed it's playback intent
		// and follows. Armed is sampled at prepare time, not mid-playback.
		// Any follow source (followSource — incl. a legacy sourceTempoMap alone) follows.
		this.prIsMi2Follow(ev).if {
			^this.prEmitMi2Follow(ev, tempoEnv, from, place)
		};
		// Sealed \mi2 started before `from`: trim it to the wall time already elapsed
		// (it plays recorded seconds on its own clock) instead of dropping it. This is
		// what the old live-\eventList follow source was mostly used for.
		((ev[\type] == \mi2) and: { (ev[\when] ? 0) < from } and: { ev[\player].notNil }
			and: { (ev[\record] ? false) != true }).if {
			var trimmed = ev.copy, p = ev[\player], tFrom;
			var clockRate = ev[\tempo] ?? { 1 / (ev[\stretch] ? 1) }; // the \mi2 type's clock
			ev[\filter] !? { |f| p = f.(p); trimmed[\filter] = nil };
			tFrom = (p.start ? 0) + ((place.(from) - place.(ev[\when] ? 0)) * clockRate);
			(tFrom >= (p.end ? p.bounds.end)).if { ^out };
			trimmed[\player] = p.from(tFrom);
			trimmed[\when] = from;
			trimmed[\dur] = nil; // \mi2 recomputes it from the trimmed bounds
			out.add((time: place.(from), send: { trimmed.copy.play }, label: \mi2));
			^out
		};
		((ev[\when] ? 0) >= from).if {
			var send = (((ev[\type] == \audioItem) and: { (ev[\record] ? false) == true })).if {
				// record-time clock stamp: the \audioItem record branch stores it
				// under (item, take) so playback can resolve the true source clock
				var split = this.prSplitArmedFollow(ev, tempoEnv, from, place);
				var stamped = split[0].copy;
				split[1].do { |pair|
					out.add((time: place.(from) + pair[0], send: pair[1],
						label: \audioItemTempoFollow))
				};
				stamped[\recordedAgainst] = this.prRecordStamp(stamped, tempoEnv);
				{ stamped.copy.play }
			} {
				var played = this.prWallSustain(ev, place);
				{ EventList.prStartEffect(played.copy).play }
			};
			out.add((time: place.(ev[\when] ? 0), send: send, label: (ev[\type] ? \event)))
		};
		^out
	}

	/* effect: { |in| ... } starts an Effect when the event SOUNDS and points the
	   event's \out at the Effect's input bus; the Effect writes to the event's
	   original \out (default 0). Starting it at send time, not add time, is the
	   point: Effect frees itself (and its bus) after 1 s of silence, so one made
	   when the list was built is gone by the next play and the voice goes silent.
	   effectChannels: is the Effect's input width (default 1); effectTime: is the
	   silence (seconds) before it frees itself (default 1 — raise it for reverb or
	   delay tails, which would otherwise be cut when the dry signal stops).
	   Inside .p / .pm arrays write it as a Ref — effect: `{ |i| ... } — since those
	   call a Function value once per event (building UGens in the language) and
	   unwrap a Ref to the Function itself. Plain Pbind and .add pass it through.
	   A mono run starts
	   one Effect on its \on and keeps every \set on that bus (prEmitMono).
	   Answers the event, ready to play. */
	*prStartEffect { |event|
		var fx = event.removeAt(\effect) ?? { ^event };
		var channels = event.removeAt(\effectChannels) ? 1;
		var time = event.removeAt(\effectTime) ? 1;
		event[\out] = Effect(fx.dereference, event[\out] ? 0, channels, time: time).bus.index;
		^event
	}

	/* fire plays events on SystemClock, where the note-off that \note and \mk
	   schedule from ~sustain counts beats as seconds — so beatDur, the tempoMap
	   and \tempoTrack moved the onsets but not the releases (legato came out as
	   legato / beatDur). Resolve the sustain in list beats here and store its wall
	   length through `place`, the way prEmitMi2Follow does for mi2 notes. Other
	   types pass through untouched: their ~sustain may not mean note length. An
	   unregistered type (e.g. defaultType \default) plays as \note — Event's own
	   fallback — so it resolves like one. */
	prWallSustain { |ev, place|
		var probe, when, sus, out, type = ev[\type] ? \note;
		Event.eventTypes[type].isNil.if { type = \note };
		[\note, \mk].includes(type).not.if { ^ev };
		probe = ev.copy;
		probe.parent ?? { probe.parent = Event.default.parent };
		sus = try { probe.use { ~sustain.value } };
		sus.isNumber.not.if { ^ev };
		when = ev[\when] ? 0;
		out = ev.copy;
		out[\sustain] = place.(when + sus) - place.(when);
		^out
	}

	// Route (c) (§9b/§10): warp a followTrack \mi2 item's internal events onto this
	// list's tempo frame and flatten each note into the schedule — one (time, send) per
	// event, no inner TempoClock (which retires the queueSize:65536 hack). The warp is
	// done in the BEAT domain and placement goes through `place`, so it composes under
	// nesting. The source comes from EventList.followSource, resolved against the take:
	//   \marks   player.tempomap — the saved selection (currentSelection or a
	//            tempoMap_ override, carried through filters), item-frame
	//   \stamp   the clock the take was RECORDED against — its recordPlayEpoch
	//            snapshot, detached, so an edited list map re-places the recorded
	//            beats instead of re-inverting through the new map
	//   \auto    \marks, else \stamp, else \list. A retimed player (quantize /
	//            warpTo — its timestamps already ARE beats) skips both: flat
	//   \list    this list's live tempoMap (no map: its beatDur) — recorded speed
	//   a Number flat, that many seconds per beat, scaled by rate
	//   a map    that map in item-frame coordinates
	// When `from` is past the item's
	// onset the item is trimmed (player.from also chases CC state); emits nothing if
	// `from` is past the whole item. A flat track reproduces the sealed \mi2 timing exactly.
	// (\mi is excluded: its fromNote(~from,~to) sub-range isn't replicated here.)
	// a saved selection to derive player.tempomap from (see \marks above)
	prHasMarks { |player|
		^player.tryPerform(\tempoMapOverride).notNil
			or: { player.tryPerform(\currentSelection).notNil }
			or: { (player.tryPerform(\selectedNotes).size) > 0 }
	}
	prEmitMi2Follow { |ev, tempoEnv, from = 0, place|
		var out    = List[];
		var player = ev[\player];
		var rate   = (ev[\tempo] ? 1) / (ev[\stretch] ? 1);
		var when0  = ev[\when] ? 0;
		// fromBeat: source (item) beat that sounds at when: — trim and rebase, as on
		// \audioItem. Item beat 0 then sits fromBeat earlier, and `from` never
		// reaches before when:, so the part before fromBeat is trimmed like a
		// mid-list start (CC state chased). toBeat: half-open end, item beats.
		var fromB  = ev[\fromBeat] ? 0;
		var b0     = when0 - (fromB / rate);
		var endBeat = ev[\toBeat] !? { |t| when0 + ((t - fromB) / rate) };
		// align: 0..1 — 1 = on the source's beats (plain follow), 0 = as performed
		// (recorded seconds from when:), in between a blend of the WALL times, as
		// on \audioItem and nested lists
		var align  = ev[\align] ?? { EventList.rangeOnly(ev).if { 0 } };
		var originBeat, tAt, tShift = 0, anchorTs, anchorW;
		var pstart, beatOff, tm, wallBase, warped, wPlayer, useMap, useSrc, mapAnchor, srcMap, srcOrigin;
		var pstart0, retimed, useStamp, stampWall, stampEp, stampBeat, stampB0, stampShift = 0;
		var secPerBeat = 1, wallOf;
		player.isNil.if { ^out };
		from = from.max(when0);
		originBeat = b0.max(from);
		ev[\filter] !? { |f| player = f.(player) };
		ev[\params] !? { |p| player = player.setParams(p) }; // \mi2 finish does this
		// Preserve the residual gap between a trim point and the first surviving note.
		pstart0 = player.start ? 0;
		tm = tempoMap;
		srcMap = EventList.followSource(ev) ? \auto;
		// a Function (excluded from the lazy pass): evaluate it in the event
		srcMap.isKindOf(Function).if { var fn = srcMap; srcMap = ev.use { fn.value } };
		// A V2 MonoMap (MapEditor.last) has no beatDomain/timeDomain for
		// prSrcTimeAt/prSrcBeatAt; convert it once, the same seam warpTo uses.
		// asAbsolute first: a list clock (or a copy of one, e.g. `t = e.tempoMap.copy`)
		// counts seconds from the list's t0 — add it back, so srcOrigin below reads
		// the take time the map starts at instead of falling back to player.start.
		srcMap.isKindOf(MonoMap).if { srcMap = srcMap.asAbsolute.asAnchorTempoMap };
		// \stamp: recordWall is the take's timestamp-0 moment in the recorded
		// playthrough's wall frame; the epoch's detached list inverts it to the beat
		// the take heard. Filters carry both epochs (copyBounds).
		stampWall = player.tryPerform(\recordWall);
		retimed = player.tryPerform(\retimed) == true;
		(srcMap == \auto).if {
			srcMap = case
			{ retimed } { 1 }
			{ this.prHasMarks(player) } { \marks }
			{ stampWall.notNil } { \stamp }
			{ \list }
		};
		(srcMap == \marks).if {
			srcMap = this.prHasMarks(player).if { { player.tempomap }.try } ?? {
				"prEmitMi2Follow: followTrack: \\marks — player has no saved selection; using \\list".warn;
				\list
			}
		};
		((srcMap == \stamp) and: { stampWall.isNil }).if {
			"prEmitMi2Follow: followTrack: \\stamp — take has no recordPlayEpoch (not recorded against a playing list); using \\list".warn;
			srcMap = \list
		};
		(srcMap.isKindOf(Symbol) and: { [\stamp, \list].includes(srcMap).not }).if {
			"prEmitMi2Follow: unknown follow source % — using flat".format(srcMap.cs).warn;
			srcMap = 1
		};
		// \list on a list with no tempoMap: recorded speed through its beatDur
		((srcMap == \list) and: { tm.isNil or: { tm.respondsTo(\beatAt).not } }).if {
			srcMap = beatDur ? TempoClock.default.beatDur
		};
		srcMap.isNumber.if { secPerBeat = srcMap };
		useStamp = srcMap == \stamp;
		useStamp.if {
			stampEp = player.recordPlayEpoch;
			// NB wallToBeat clamps at 0 under a tempoEnv: notes played before the
			// recorded playthrough's beat 0 collapse onto it.
			stampBeat = { |ts| stampEp[\list].wallToBeat(stampWall + ts, stampEp[\tempoEnv]) };
			stampB0 = stampBeat.(pstart0);   // recorded beat of the item's start
		};
		useMap = srcMap == \list;
		// general case: a map OBJECT stamped on the event — the take's own map, in
		// item-frame coordinates (independent of this list's tempoMap)
		useSrc = useMap.not and: {
			srcMap.respondsTo(\timeAt) and: { srcMap.respondsTo(\beatAt) }
		};
		// item-frame beat that sounds at list beat originBeat (== originBeat until rate != 1)
		mapAnchor = b0 + ((originBeat - b0) * rate);
		// Where item-seconds 0 sits in the player's own timeline — prSrcTimeAt/BeatAt
		// measure from the map's domain start, so this is that start as a take
		// timestamp. In order: a MIDIItemTempoMap's t0 (its times were rebased by t0 at
		// construction, so it reports timeDomain [0, ...] and the start is invisible
		// there); an absolute-origin map's own domain start (asMonoMap(origin:
		// \absolute)); else player.start, the general convention that a map's domain
		// starts where the item does. Wrong here and the take shifts by the gap from
		// its start to the first marked note. A relative-origin asMonoMap of a t0 map
		// is the one unfixable case — it discarded t0, and its domain start of 0 is
		// indistinguishable from an honestly item-start-based map. Use \absolute.
		// The trim below moves the timestamps, so the origin moves with them.
		srcOrigin = srcMap.tryPerform(\t0) ?? {
			var d = (srcMap.tryPerform(\timeDomain) !? (_.first)) ? 0;
			(d != 0).if { d } { player.start ? 0 }
		};
		// the ORIGINAL take timestamp that sounds at list beat lb — in the player's
		// own time domain: recorded seconds through the map when one is in play,
		// else flat beats-as-seconds (a beat-domain cut on a map source trims at the
		// wrong recorded second AND shifts the inversion's rel-origin, skewing every
		// note after a mid-list `from`)
		tAt = { |lb|
			var ma = b0 + ((lb - b0) * rate);
			useStamp.if {
				// the take timestamp that was heard at recorded beat stampB0 + item beat
				stampEp[\list].beatToWall(stampB0 + (ma - b0), stampEp[\tempoEnv]) - stampWall
			} {
				useSrc.if { srcOrigin } { pstart0 } + (useMap.if {
					tm.timeAt(ma) - tm.timeAt(b0)
				} {
					useSrc.if {
						this.prSrcTimeAt(srcMap, ma - b0)
					} {
						(lb - b0) * rate * secPerBeat
					}
				})
			}
		};
		align.notNil.if { anchorTs = tAt.(when0); anchorW = place.(when0) };
		(from > b0).if {
			var tFrom = tAt.(from);
			(tFrom >= (player.end ? player.bounds.end)).if { ^out }; // fully before `from`
			player = player.from(tFrom); // rebases to 0 and chases CC state to tFrom
			srcOrigin = srcOrigin - tFrom; // timestamps moved, so the origin does too
			tShift = tFrom;                // ... and stampBeat/align read ORIGINAL timestamps
			stampShift = tFrom;
		};
		pstart = player.start ? 0;
		beatOff = case
			{ useMap } {
				// + the trim residual: see pstart0. Zero when untrimmed.
				var startSec = tm.timeAt(mapAnchor) + (pstart - pstart0);
				// TempoMap (\clamp) freezes the beat past the map's ends, where
				// MIDIItemTempoMap (\carry) keeps the endpoint tempo going — item
				// events past the map's end behave differently per base map class.
				(tm.respondsTo(\extrapolation) and: { tm.extrapolation == \clamp }).if {
					"prEmitMi2Follow: base tempo map clamps at its ends — item events past the map's end freeze at the boundary beat".warn
				};
				{ |rel| (tm.beatAt(startSec + rel) - mapAnchor) / rate }
			}
			{ useSrc } {
				var itemAnchor = mapAnchor - b0;
				var itemOff = pstart - srcOrigin; // rel (from player.start) -> item seconds
				(srcMap.respondsTo(\extrapolation) and: { srcMap.extrapolation == \clamp }).if {
					"prEmitMi2Follow: source map clamps at its ends — item events past the map's end freeze at the boundary beat".warn
				};
				{ |rel| (this.prSrcBeatAt(srcMap, rel + itemOff) - itemAnchor) / rate }
			}
			{ useStamp } {
				// item beat = recorded beat - recorded beat of the item's start, so
				// when: places the take's start; a later edit to this list's map
				// re-places those beats instead of re-inverting through the new map
				var itemAnchor = mapAnchor - b0;
				{ |rel| (stampBeat.(rel + pstart + stampShift) - stampB0 - itemAnchor) / rate }
			}
			{ { |rel| rel / (rate * secPerBeat) } };
		wallBase = place.(originBeat);
		// wall time of a note: its list beat's, blended toward as-performed by align
		wallOf = { |rel, nb|
			var w = place.(nb);
			align.isNil.if { w } {
				(anchorW + ((rel + pstart + tShift - anchorTs) / rate)).blend(w, align)
			}
		};
		warped = List[];
		player.midiEvents.do { |e|
			var c   = e.copy;
			var rel = (e[\timestamp] ? 0) - pstart;
			var nb  = originBeat + beatOff.(rel);
			var w   = wallOf.(rel, nb);
			// releases always pass: no hung notes. A pedal-up (damper/sostenuto
			// below 64) is a release too — dropping one past toBeat leaves the
			// pedal down and every note under it ringing.
			var isOn = (e[\midicmd] == \noteOff
				or: { e[\midicmd] == \control
					and: { [\damper, \sostenuto, 64, 66].includes(e[\ctlNum]) }
					and: { (e[\control] ? 127) < 64 } }).not;
			// toBeat cuts in list beats; under align a trimmed start can blend a note
			// before `from` — drop it rather than fire it late
			(isOn and: { (endBeat.notNil and: { nb >= endBeat })
				or: { align.notNil and: { e[\midicmd] == \noteOn } and: { w < (wallBase - 1e-9) } } }).not.if {
				c[\timestamp] = w - wallBase;
				e[\sustain] !? { |sus|
					c[\sustain] = wallOf.(rel + sus, originBeat + beatOff.(rel + sus)) - w
				};
				warped.add(c)
			}
		};
		wPlayer = MIDIItemPlayer(warped, player.source);
		wPlayer.start = 0; // timestamps are already wall-relative to wallBase
		wPlayer.play(ev[\mk] ? MicroKeys(\default), sched: { |t, func|
			out.add((time: wallBase + t, send: func, label: \mi2))
		});
		^out
	}

	// §10c: dispatch the prepared sends from ONE Routine walking the sorted schedule.
	// (One schedAbs per entry overflows SystemClock's fixed-size global queue on dense
	// \mi2 takes — "scheduler queue is full" — and dropped everything after it.) Each
	// send runs `latency` early and self-bundles at +latency (event latency /
	// makeBundle), landing at item.time; sends are lightweight by construction (all
	// heavy work happened in prepare), so same-time sends running back-to-back can't
	// stall the logical clock the way the old playFrom actions did. The generation
	// bump cancels any previous playback of this list; stop cancels this one (the
	// routine breaks at its next wake).
	fire { |sched|
		var lat = Server.default.latency ? 0.2;
		var gen, sorted;
		// `<=` keeps insertion order for equal times, so setup events precede notes.
		sorted = sched.asArray.sort { |a, b| (a[\time] ? 0) <= (b[\time] ? 0) };
		// Replaying replaces the old transport. Release any mono synths it already
		// created before installing the freshly prepared playback-local states.
		this.prStopMonos;
		prPlayGen = prPlayGen + 1;
		gen = prPlayGen;
		prActiveMonos = IdentitySet.new;
		sorted.do { |item|
			item[\monoState] !? { |state| prActiveMonos.add(state) }
		};
		Routine {
			var t = thisThread.seconds;
			block { |break|
				sorted.do { |item|
					var due = (item[\time] ? 0) - lat;
					(due - t).max(0).wait;
					t = t.max(due);
					(gen != prPlayGen).if { break.value };
					item[\send].value;
				}
			};
			// Natural mono-off entries normally made every state inert already. This
			// is also a final safety net for a malformed/truncated compiled run.
			(gen == prPlayGen).if { this.prStopMonos }
		}.play(SystemClock);
	}

	prStopMonos {
		prActiveMonos.notNil.if {
			prActiveMonos.do { |state| state[\off].value }
		};
		prActiveMonos = IdentitySet.new;
	}

	// Cancel anything scheduled by fire (pending sends check the generation first)
	// and release mono nodes which have already been created.
	stop {
		prPlayGen = prPlayGen + 1;
		this.prStopMonos
	}

	// Make this the list \symbol.add and the EventList class methods write to.
	// Returns this, so it chains: EventList(\verse2, \default).current.clear.
	current { ^current = this }

	/*
	 Scope \symbol.add & co. to this list while func runs, so every add in the block
	 visibly belongs to it (and folds with it):
		EventList(\verse).clear.use { \bass.add(0, freq: 99); EventList.play(0) };
	 func runs in a scratch Environment — env if given, else a fresh one — parented
	 to the caller's, so outer ~vars still read through and ~writes stay in the
	 scratch. *current answers the innermost enclosing use before the classvar. The
	 list's own env is never pushed: it holds sequencing bookkeeping and is offered
	 to nested children. Does not clear. Leaving a top-level use without error makes
	 this the classvar current, so EventList.play and spot-evaluated .add lines
	 target the list just built; a nested use leaves it alone. Answers this.
	*/
	use { |env, func|
		var scratch, parented, prevOwner;
		func.isNil.if { func = env; env = nil };
		scratch = env ?? { Environment.new };
		parented = scratch.parent.isNil and: { scratch !== currentEnvironment };
		parented.if { scratch.parent = currentEnvironment };
		prevOwner = scratch[\prEventListUse];
		scratch[\prEventListUse] = this;
		protect {
			scratch.use { func.value(this) }
		} {
			scratch[\prEventListUse] = prevOwner;
			parented.if { scratch.parent = nil }
		};
		currentEnvironment[\prEventListUse].isNil.if { current = this };
		^this
	}

	clear {
		this.prStampSource(true);
		events = List[];
		preview = nil;
		this.tempoMap = nil;   // through the setter: also drops the beat->wall cache
		beatDur = nil;
		batchTempoEnv = nil;   // derived from events, which just went away
		batchMonoStates = IdentityDictionary.new;
	}

	/* Record where this list is built (Origin). clear claims the list outright;
	   a first add claims it only if unclaimed, so a block merely reading another
	   block's list (EventList(\groove).events) never claims it. Only registered
	   lists: an *anon list has a name but cannot be looked up by it. */
	prStampSource { |claim = false|
		(name.notNil and: { all[name] === this }
			and: { claim or: { Origin.at(\EventList, name).isNil } }).if {
			Origin.stamp(this, \EventList, name)
		}
	}

	clearContext { context = List[] }

	size { ^events.size }

	do { |func| events.do(func) }

	at { |index| ^events[index] }
}

// Sugar: \bass.add(0, freq: 999, ...) → EventList.current.add tagged with name: \bass.
// Mirrors EventList *add's three branches (scalar/Array/Event when) since SC has no
// way to splat kwargs through to another method.
+ Symbol {
	// Stamp \name, then let EventList.add infer and fan out.
	add { |...args, kwargs|
		var when = args[0];
		var list = EventList.current;
		args[1].isKindOf(Pattern).if { ^list.addPattern(when ? 0, args[1], eventName: this) };
		kwargs = kwargs ++ [\name, this];
		when.isKindOf(Event).if {
			when[\name] = this;
			^list.add(when)
		};
		// Leave \when unset when not given, as EventList.add does: a sequenced list
		// reads an explicit when: as a gap from the previous section, so a forced 0
		// would stack every section on beat 0.
		^list.add(when.notNil.if { (when: when) } { () } ++ kwargs.asEvent)
	}

	addPattern { |when=0, pattern, maxEvents, maxWhen=300|
		^EventList.current.addPattern(when, pattern, maxEvents, maxWhen, this)
	}

	addClockPattern { |when=0, dur, pattern, maxEvents, maxWhen=300|
		^EventList.current.addClockPattern(when, dur, pattern, maxEvents, maxWhen, this)
	}

	// \piano.addItem(Take(\piano, 0), at: 8, followTrack: \marks). An audio Take's
	// keywords go into its event, so \name rides along with them; a MIDI take
	// ignores keywords, so its inserted events are named after the fact.
	addItem { |...args, kwargs|
		var isAudio = args.keep(2).any(_.isKindOf(Take));
		var added;
		isAudio.if { kwargs = (kwargs ? []) ++ [\name, this] };
		added = EventList.current.performArgs(\addItem, args, kwargs ? #[]);
		(isAudio.not and: { added.isKindOf(Collection) }).if {
			added.do { |e| e.isKindOf(Event).if { e[\name] = this } }
		};
		^added
	}
}
