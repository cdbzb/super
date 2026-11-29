MicroKeys {
	var <>array,<>keys, <>namedList, <>tuningDeltas, tuningFunction, <heldNotes, <damperDown = false, <>down, <>downChannel,  <>storedCCValues, <name, <item, <>active=false, <>sounding;
    //state of these will only change during monitoring
    classvar <>ccs;
	//when monitoring is enabled we set these to be the same as the classvar
	var instanceCCs;
	var <>synthFunc;
	var <defName;
	/*
	 Hash of the (funcOrDefname, params) pair this instance's \synth step was last
	 built from. `all` is keyed by name — and must stay that way, since MIDIdef
	 names, the CC registry and cmdPeriod cleanup all key off name — so *new
	 compares this hash instead of the key to decide whether a repeat call is a
	 plain lookup or a request for a different configuration.
	*/
	var <configHash;
    var <>species;
	// MonoKeys-specific variables
	var <monosynth, <>constantVel=false;
	// Current channel tracking for MPE detection
	var <currentChannel;
	var <>polyFunc;
	var <>modMap;
	var <>modState;
	classvar <all, <current;
	/* names whose MicroKeysLibrary block is running (*prFromLibrary), so a block
	   that only says MicroKeys(\x) does not load itself again */
	classvar prLibraryLoading;
	classvar <type=\mk;
	classvar <>excludeSrcIDs;
	var tuningFunction;
	// methods to make "standard" params
	*freq {
		^{|mk| {\freq.kr(900) * (\poly.kr(0) / 127 + (\bend.kr(0) * \bendRange.kr(2))).midiratio} }
	}
	doNoteOn { |amp midinote params silent channel=0|
		case 
		{ species == \poly } {
			silent.isNil.if{
				this.noteOnFunction.(amp, midinote, channel, nil, params)//.debug("noteOn")

				=> {|e| this.register(e)} // register method could be moved here
			}
		}
		{ species == \mono } {
			( down.size == 0 ).if{
				var synths = this.noteOnFunction.(amp, midinote, nil, nil, params).synths;
				monosynth = modMap.notNil.if {
					modState.copy.putAll((
						synth: synths, num: midinote, vel: amp/127
					))
				}{ synths };
				monosynth.notNil.if {
					modMap.notNil.if { this.applyMods(monosynth) };
					down.add(midinote);
                    downChannel.put(midinote, channel);
					currentChannel = channel; // Track the current channel
				}
			}{
				var event, func = namedList.deepCopy;
				func.removeAt(\synth);
				event = func.reverse.inject(I.d, {|i j| try{i <> j}}).(amp, midinote, nil, nil, params);
				event.notNil.if{
					modMap.notNil.if {
						monosynth[\num] = event.num;
						monosynth[\vel] = event.vel;
						this.applyMods(monosynth);
					}{
						monosynth.set(
							\num, event.num, \freq, event.num.midicps,
						);
						constantVel.not.if {
							monosynth.set(\vel, event.vel, \amp, event.vel )
						};
					};
					down.add(midinote); // raw midinote for bookkeeping
                    downChannel.put(midinote, channel);
					currentChannel = channel; // Update current channel
				};
						// move this line down here to allow tracking outside the range
						// down.add(midinote); // raw midinote for bookkeeping
						
			}
		};
	}
	storeCCValues {
		^storedCCValues = CC.getValues(this.name)
	}
	restoreCCValues {
		^CC.setValues(storedCCValues, this.name)
	}
	*initClass{
        ccs = ();
		excludeSrcIDs = Set[-496537509]; // RME ARC

		MyFree.add({ MicroKeys.all.do {|i| i.unmonitor; i.clearVoiceState } });
		
		Event.addEventType(\mkOff, {});

		Event.addEventType(\mk2, {
			~instrument =  ~mk.doNoteOn(~amp * 127, ~midinote, ~params).asDefName ;
		});

		Event.addEventType(\mk, {
			var mk = ~mk.isKindOf(Symbol).if{ MicroKeys(~mk) }{ ~mk };
			var sustain = ~sustain;
			var latency = ~latency;
			var midinote = ~midinote;
			var channel = ~channel;
			Server.default.makeBundle(latency, { mk.doNoteOn(~amp * 127, midinote, ~params, ~silent, channel) });
			fork{
				sustain.().wait;
				mk.doNoteOff(midinote, latency, channel)
			}
		});
		Event.addEventType(\setCC, {
			Server.default.makeBundle(~latency, 
                // {var cc = CC(~ctlNum, mk: ~mk); cc.setRaw(~control * cc.rawScale) }
                { 
					var mk = ~mk.isKindOf(Symbol).if{ MicroKeys(~mk) }{ ~mk };
					[~mk, mk, ~control, ~ctlNum].postln;
					mk.doCC(~control, ~ctlNum, ~channel)
				} //TODO change 127 for bend
            ) 
		});

		//deprecate
		// Event.addEventType(\setBend, {
		// 	Server.default.makeBundle(~latency, { CC(~ctlNum, mk: ~mk).setRaw(~control * 16384) }) 
		// });
		Event.addEventType(\setDamper, {
			var mk = ~mk.isKindOf(Symbol).if{ MicroKeys(~mk) }{ ~mk };
			Server.default.makeBundle(~latency, { mk.setDamper(~control) })
		});
		Event.addEventType(\setPoly, {
			var mk = ~mk.isKindOf(Symbol).if{ MicroKeys(~mk) }{ ~mk };
			( mk.keys[~midinote] != 0 ).if {
				 Server.default.bind{
					 mk.doPoly( ~polyTouch, ~midinote )
				 }
			}{
				~type = \rest
			}
		});
        Event.addEventType(\setCC74, {
            var mk = ~mk.isKindOf(Symbol).if{ MicroKeys(~mk) }{ ~mk };
            Server.default.makeBundle(~latency, { mk.doCC74(~control * 127, ~channel ? 1) })
        });

        Event.addEventType(\setPressure, {
            var mk = ~mk.isKindOf(Symbol).if{ MicroKeys(~mk) }{ ~mk };
            Server.default.makeBundle(~latency, { mk.doPressure(~control * 127 , ~channel ? 1) })
        });
        Event.addEventType(\setBend, {
            var mk = ~mk.isKindOf(Symbol).if{ MicroKeys(~mk) }{ ~mk };
            Server.default.makeBundle(~latency, { mk.doBend(~control * 16383 + 8192, ~channel ? 1) })
        });
        Event.addEventType(\microKeys, {
            var mk = MicroKeys(~name, ~synthFunc, ~params, ~species ? \poly);
            ((~species.notNil) && (mk.species != ~species)).if {
                mk = (~species == \mono).if{ mk.mono }{ mk.poly }
            };
            ~synthFunc.notNil.if { mk.synth_(~synthFunc) };
            ~modMap.notNil.if { mk.modMap = ~modMap };
            ~tuning.notNil.if { mk.tuning_(~tuning) };
            ~velCurve.notNil.if { mk.velCurve_(~velCurve) };
            ~range.notNil.if { mk.range_(~range) };
            ~mk = mk;
        });
        all = Dictionary(256)
	}
	/* A named copy of mk. stamp: false for throwaway copies (MIDIItem's per-play
	   copy, named with a UniqueID): Origin would otherwise record a fresh
	   MicroKeys:harp1010 in the sending block's drawer on every send. */
	*newFrom { |mk itemName stamp = true|
		var newName = mk ++ itemName => _.asSymbol;
		var new, old, func ;
		all[newName].notNil.if {
			stamp.if { Origin.stamp(all[newName], \MicroKeys, newName) };
			^all[newName]
		} { 
			old = MicroKeys(mk);
			// old = MicroKeys.all[mk];
			// new = super.new.init(newName) ;
			new = old.class.new(newName, species: old.species);
			new.namedList = old.namedList.deepCopy;
			new.tuningDeltas = old.tuningDeltas;
			new.storedCCValues = old.storedCCValues;
			new.modMap = old.modMap;
			new.modState = old.modState.copy;
			// A VSTKeys forwards to a hosted plugin — carry the VSTI/controller across
			// the copy or the played instance has no plugin to send to. We hold the VSTI
			// (not the raw controller), so this reference re-resolves the fresh controller
			// after Cmd-. rebuilds the plugin (prMidi derefs controller.controller lazily).
			old.isKindOf(VSTKeys).if { new.controller = old.controller };
			func = old.synthFunc;
			func.isKindOf(Symbol).if{
				new.synth_(func) 
			} {
				(mk: newName).use{ SynthDef(newName, func).add.name };
				new.synth_(newName);
			};
			stamp.if { Origin.stamp(new, \MicroKeys, newName) };
			^new
		}  
	}
	*new { |name func params species=\poly|
		var cached, sig;
		// A VSTI / VSTPluginController arg means "forward notes to the plugin", not
		// "build a SynthDef from this". Route to VSTKeys so we don't feed it to
		// asSynthDef (which yields a bogus def and a "SynthDef not found" at note time).
		(func.isKindOf(VSTI) or: { func.isKindOf(VSTPluginController) }).if {
			^VSTKeys.vst(name, func)
		};
		(name.isKindOf(VSTI) or: { name.isKindOf(VSTPluginController) }).if {
			^VSTKeys.vst(func, name)   // MicroKeys(aVSTI) or MicroKeys(aVSTI, \piano)
		};
		name.isKindOf(Function).if {
			func = name;
			name = func.cs.hash.asSymbol;
		};
		cached = all[name];
		cached.notNil.if {
			/*
			 A bare MicroKeys(\name) is a lookup — answer the live instance untouched.
			 A call that carries a func or params is asking for THAT configuration, so
			 rebuild the \synth step when it differs from what the instance was built
			 with; the old code returned the cached instance and dropped the new params
			 on the floor. Rebuilding in place (rather than making a second instance)
			 keeps everything keyed to the name: MIDIdefs, CC registry, monitor state,
			 and any chain steps added with .add.
			*/
			(func ? params).notNil.if {
				this.prWarnRedefinition(name);
				sig = this.prConfigHash(func ? name, params);
				(sig != cached.configHash).if {
					cached.prReconfigure(func ? name, params, sig)
				};
				/* a call carrying a configuration is a (re)definition */
				Origin.stamp(cached, \MicroKeys, name)
			};
			^cached
		};
		(func ? params).isNil.if {
			this.prFromLibrary(name) !? { |mk| ^mk }
		} {
			this.prWarnRedefinition(name)
		};
		cached = super.new.init(name, func, params, species);
		/* Only a call that says what the MicroKeys is defines it. A bare
		   MicroKeys(\default).monitor builds one with defaults when it is not
		   cached yet, but defines nothing in the block that happens to run it. */
		(func ? params).notNil.if { Origin.stamp(cached, \MicroKeys, name) };
		^cached
	}
	/*
	 MicroKeysLibrary (~/home/org_roam_files/MicroKeysLibrary.org, or any org file
	 in Origin.orgFiles): a #+NAME: MicroKeys:harp block holds the configuration
	 for a MicroKeys that is not vanilla (another SynthDef than its name, params,
	 species, modMap). Sound only: velCurve and range stay in setup/song code.

	 A bare MicroKeys(\harp) that is not cached runs that block, so songs just say
	 mk: \harp. No block: built from the SynthDef of the same name, as before.
	 Editing: change the block and ,. it (or MicroKeys.block(\harp)); the live
	 instance is reconfigured in place.
	*/
	*prFromLibrary { |name|
		var b;
		prLibraryLoading = prLibraryLoading ?? { IdentitySet.new };
		(name.isKindOf(Symbol).not or: { prLibraryLoading.includes(name) }).if { ^nil };
		b = Block(this.blockName(name));
		b.locate(false).not.if { ^nil };
		prLibraryLoading.add(name);
		/* run, not value: we only get here when the MicroKeys is not built */
		{ b.run }.protect { prLibraryLoading.remove(name) };
		^all[name] ?? {
			("MicroKeys: % ran but built no MicroKeys(".format(b) ++ "\\" ++ name ++ ")").warn;
			nil
		}
	}

	/* A configuring call for a name that has a library block, made from outside
	   that block, silently changes the shared instrument for every song. Warn;
	   unknown callers (post window, .scd without context) are let through. */
	*prWarnRedefinition { |name|
		var here, b, last;
		name.isKindOf(Symbol).not.if { ^this };
		here = Origin.here;
		(here.isNil or: { here[1].isNil }).if { ^this };
		b = Block(this.blockName(name));
		b.locate(false).not.if { ^this };
		last = b.line + b.code.split($\n).size - 1;
		((here[0].standardizePath == b.path) and: { here[1] >= (b.line - 1) } and: { here[1] <= last }).if { ^this };
		("MicroKeys: \\" ++ name ++ " redefined from %:% (library: %:%); ".format(
			here[0].basename, here[1], b.path.basename, b.line)
			++ "use MicroKeys.newFrom(\\" ++ name ++ ", \"variant\") or a new name").warn
	}

	/*
	 A params value reaches us either as an Event — (rel: 0) — or already as a flat
	 [\mix, 0, \release, 1] arg array, depending on the caller. Answer arg pairs for
	 either. `array ++ anEvent` iterates the Event's VALUES only, which is how
	 (rel: 0) used to append a bare 0 and let the SynthDef default win.
	*/
	*prAsPairs { |params|
		^case
			{ params.isNil } { [] }
			{ params.isKindOf(Dictionary) } { params.asKeyValuePairs }
			{ params.asArray }
	}
	/*
	 Identity of a \synth-step configuration. Compile strings, not identityHash: a
	 Function recompiles to a new object every evaluation, so identityHash would
	 report "changed" on every identical call.
	*/
	*prConfigHash { |funcOrDefname params|
		^(funcOrDefname.asCompileString ++ (params ? ()).asCompileString).hash
	}
	prReconfigure { |funcOrDefname params sig|
		this.synth_(funcOrDefname, params);
		configHash = sig ? this.class.prConfigHash(funcOrDefname, params)
	}
	*mono { |name func params|
		^this.new(name, func, params, \mono)
	}
	// A MicroKeys whose notes/CC/bend/pedal are forwarded to a VST instrument
	// (VSTPluginController) instead of spawning server Synths. `MIDIItem.play(mk)`
	// and the \mi2 event type then route straight into the plugin.
	*vst { |name controller|
		^VSTKeys.vst(name, controller)
	}
	init { |aName func params argSpecies=\poly|
		name = aName;
		species = argSpecies;
		namedList = NamedList.new;
		tuningDeltas = 0 ! 128; // Initialize tuningDeltas
		tuningFunction = { |tuning| { |e| e.num = e.num + tuningDeltas.wrapAt(e.num); e }};
        //scale vel and set raw to n
        //should I alternatively set raw to c?
        //...because raw is used by register to determine storage
		namedList.add( \event, {|v n c r params| (vel: v/127, num: n, chan: c, src: r, raw: n, params: params) });

		this.synth_(func ? name, params);
		configHash = this.class.prConfigHash(func ? name, params);
		// this.synth_(
		// 	func !? {|i| (mk: name).use{ i.asDefName }} ? I.d);
			
		
		// Initialize keys based on species
		case 
		{ species == \mono } {
			keys = 0 ! 128;
			down = List[];
			downChannel = ();
			currentChannel = nil;
		}
		{ species == \poly } {
			keys = List[] ! 128;
			sounding = Set[];
		};
		
		heldNotes = IdentitySet[];
		polyFunc = {|k v| k.set(\poly, v)};
		modState = (bend: 0, poly: 0, pressure: 0, expr: 0);

		all.add(name -> this);
		instanceCCs = ()
	}
	synth_ { |funcOrDefname params|
		// Flattened once here, not per note. Constructor params go in FIRST so a
		// per-note e.params wins on a key collision.
		var pairs = MicroKeys.prAsPairs(params);
		funcOrDefname.isKindOf(Symbol).if{
			synthFunc.isKindOf(Function).not.if { synthFunc = funcOrDefname };
			defName = funcOrDefname;
			namedList.add( \synth,
				{ |e|
					e.silent.isNil.if {
						e.synths = Synths(
							funcOrDefname, 
							[\freq, e.num.midicps, \amp, e.vel, \num, e.num] 
							++ pairs
							++ MicroKeys.prAsPairs(e.params)
						)
					};
					e
				}
			)
		}{ //otherwise should be a Function
			//needs to return an Event with synth in synth:
			synthFunc = funcOrDefname;
			// forward params — the recursive call is what actually builds the \synth
			// step, so dropping them here loses MicroKeys(\x, { ... }, params: ...)
			this.synth_((mk: name).use{ funcOrDefname.asSynthDef.add.name }, params)
		};
		namedList.dump
	}
	tuning_ { |tuning root| //todo add root
		tuningDeltas = Tuning.at(tuning).semitones.collect{|i x| i - x};
		tuning.notNil.if{ namedList.add(
			\tuning, 
			tuningFunction.(tuning),
			addAction: \addBefore,
			otherName: \synth
		) };
		namedList.dump
	}
	velCurve_ { |curvatureOrEnv, range|
		var env = curvatureOrEnv.isKindOf(Env).if {
			curvatureOrEnv
		} {
			Env(range ? [0, 1], [1], [curvatureOrEnv])
		};
		namedList.add (
			\velCurve,
			{ |e| e.vel = env.at(e.vel ? 0) },
			addAction: \addAfter,
			otherName: \event
		);
		namedList.dump
	}
	get { |key|
		^namedList[key]
	}
	add { |key func addAction target|
		namedList.add(key, func, true, addAction, target)
	}
    addFunc {|key func| 
        namedList.addBefore(key, func, \synth);
        namedList.dump
    }
	removeFunc { |key|
		namedList.removeAt(key);
        namedList.dump
	}
	current { current = this }
	asEvent {
		^(type: \microKeys, name: name, synthFunc: synthFunc, species: species, modMap: modMap)
	}

	// split_ { |r| range = r }
	range_ { |array| 
	  this.add(\range, {|e| array.includes( e.num ).not.if{e.silent_(true)}; e}, \addAfter, \event);
	}
	register { |event|
        var channel = event[\chan];
        //check for MPE
        var notMPE = (channel.isNil or: try{ channel == 0});
		var index = notMPE.if{
				event.raw
			}{
				channel
			};
		var voice = modMap.notNil.if {
			modState.copy.putAll((
				synth: event[\synths],
				num: event[\num], vel: event[\vel]
			))
		}{
			event[\synths]
		};
		keys[index].add(voice);
		modMap.notNil.if { this.applyMods(voice) };
		event[\synths] !? {|s| s.synths.do {|i|
			sounding.add(i);
			i.onFree({ sounding.remove(i)})
		}};
	}
	noteOnFunction {
		// ^namedList.array.reverse.inject(I.d, _ <> _)
		^namedList.array.reverse
		// .collect({|func| {|e| e.notNil.if{ func.(e) } } })
		.inject(I.d, {|i j| i <> j  }) //this should return an event with and raw synth or Synths
	}
	// heldNotes holds the VOICES whose noteOff arrived under the pedal (taken
	// out of keys, so later noteOffs on that pitch can't release a stale one);
	// pedal-up releases them. Half-pedal convention: >= 64 is down.
	setDamper {|num| 
		damperDown = num >= 64;
		damperDown.not.if {
			heldNotes.do { |voice| modMap.notNil.if { voice[\synth].release }{ voice.release } };
			heldNotes = IdentitySet[] 
		} 
	}
	doNoteOff {|midinote latency=0 channel=1| 
		name.debug("noteOff");
		case 
		{ species == \poly } {
			Server.default.makeBundle(
				latency + 0.02, //TODO this should check to see if the note is sounding instead of 0.02 fudge factor
				{ try {
					var index = (channel.isNil or: (channel == 0)).if {midinote}{channel};
					var voice = keys[index].removeAt(0);
					damperDown.if { voice !? { heldNotes.add(voice) } } {
						modMap.notNil.if { voice[\synth].release }{ voice.release }
					}
				} }
			)
		}
		{ species == \mono } {
			Server.default.makeBundle(latency + 0.02, {
				(down.size <= 1).if{
					modMap.notNil.if { monosynth[\synth].release }{ monosynth.release };
					down.remove(midinote);
					downChannel.put(midinote, nil);
					currentChannel = nil; // Clear current channel when no notes playing
				}{
					down.remove(midinote);
					downChannel.put(midinote, nil);
					//update channel to previous
					currentChannel = downChannel[down.last];
					modMap.notNil.if {
						monosynth[\num] = down.last;
						this.applyMods(monosynth);
					}{
						monosynth.set(\num, down.last, \freq, down.last.midicps)  // snap back to previous note
					}
				};
			});
		};
	}
	applyMods { |voice|
		modMap.keysValuesDo {|param, func|
			voice[\synth].set(param, voice.use { func.() })
		}
	}
	updateVoices { |key, val, chan=1|
		var keyIndex = ((chan == 0) || (chan == 1)).if{ 0 }{ chan };
		((chan == 0) || (chan == 1)).if {
			128.do{|i|
				keys[i].do{|voice|
					voice[key] = val;
					this.applyMods(voice);
				}
			}
		} {
			keys[keyIndex].do{|voice|
				voice[key] = val;
				this.applyMods(voice);
			}
		}
	}
	doPoly {|val num|
		var normVal = val / 127.0;
		modState[\poly] = normVal;
		case
		{ species == \poly } {
			modMap.notNil.if {
				keys[num].do{|voice|
					voice[\poly] = normVal;
					this.applyMods(voice);
				}
			}{
				polyFunc.(keys[num][0], val, num)
			}
		}
		{ species == \mono } {
			modMap.notNil.if {
				monosynth[\poly] = normVal;
				this.applyMods(monosynth);
			}{
				polyFunc.(monosynth, val, num)
			}
		};
	}
	record {
		this.recordMe
	}
doCC {|val cc chan=1|

	cc = cc.asSymbol;
    //sets for all ccs inc damper and expression — val is 0-1
    ccs.put(cc, val);

    [\0, \74, \64].includes(cc).if {^nil};

    modMap.notNil.if {
        var ccKey = ("cc" ++ cc).asSymbol;
        modState[ccKey] = val;
        this.updateVoices(ccKey, val, chan)
    };
    case
    { species == \poly } {
        sounding.do{|synth| synth.isPlaying.if { synth.set(cc, val) } }
    }
    { species == \mono } {
        modMap.notNil.if {
            monosynth[\synth].set(cc, val)
        }{
            monosynth.set(cc, val)
        };
    };
}
doCC74 {|val chan=1|
    var normVal = val / 127.0;
    modState[\expr] = normVal;
    case
    { species == \poly } {
        modMap.notNil.if {
            this.updateVoices(\expr, normVal, chan)
        } {
            var keyIndex = ((chan == 0) || (chan == 1)).if{ 0 }{ chan };
            ((chan == 0) || (chan == 1)).if {
                keys.do{|keyList| keyList.do{|synth| synth.set(\expr, normVal) } }
            } {
                keys[keyIndex].do{|synth| synth.set(\expr, normVal) }
            }
        }
    }
    { species == \mono } {
        modMap.notNil.if {
            monosynth[\expr] = normVal;
            this.applyMods(monosynth);
        }{
            monosynth.set(\expr, normVal)
        }
    };
}
doPressure {|val chan=1|
    var normVal = val / 127.0;
    modState[\pressure] = normVal;
    case
    { species == \poly } {
        modMap.notNil.if {
            this.updateVoices(\pressure, normVal, chan)
        } {
            var keyIndex = ((chan == 0) || (chan == 1)).if{ 0 }{ chan };
            ((chan == 0) || (chan == 1)).if {
                keys.do{|keyList| keyList.do{|synth| synth.set(\pressure, normVal) } }
            } {
                keys[keyIndex].do{|synth| synth.set(\pressure, normVal) }
            }
        }
    }
    { species == \mono } {
        ((chan == 0) || ((down.size > 0) && (chan == currentChannel))).if {
            modMap.notNil.if {
                monosynth[\pressure] = normVal;
                this.applyMods(monosynth);
            }{
                monosynth.set(\pressure, normVal)
            }
        }
    };
}
doBend {|val chan=1|
    var bendValue = (val - 8192) / 8192.0; // normalize bend from -1 to 1
    modState[\bend] = bendValue;
    case
    { species == \poly } {
        modMap.notNil.if {
            this.updateVoices(\bend, bendValue, chan)
        } {
            var keyIndex = ((chan == 0) || (chan == 1)).if{ 0 }{ chan };
            ((chan == 0) || (chan == 1)).if {
                keys.do{|keyList| keyList.do{|synth| synth.set(\bend, bendValue) } }
            } {
                keys[keyIndex].do{|synth| synth.set(\bend, bendValue) }
            }
        }
    }
    { species == \mono } {
        modMap.notNil.if {
            monosynth[\bend] = bendValue;
            this.applyMods(monosynth);
        }{
            monosynth.set(\bend, bendValue)
        }
    };
}
monitor { |offLatency = 0.02|
	CmdPeriod.add(this);
	active = true;
	current = this;
	// storedCCValues.notNil.if{ this.restoreCCValues };
	CC.all[name].do(_.activate);

	//set to current state when monitoring begins
	instanceCCs = ccs;
	// seed modState with current physical CC values
	modMap.notNil.if {
		ccs.keysValuesDo{|k v| modState[("cc" ++ k).asSymbol] = v }
	};
	//if we are monitoring a cc we set these
    MIDIdef.cc(\setClassCCs, {|v n c src| excludeSrcIDs.includes(src).not.if{ ccs.put(n.asSymbol, v / 127.0) } });
	MIDIdef.cc(\microCC ++ name => _.asSymbol, {|val num chan src| excludeSrcIDs.includes(src).not.if{ this.doCC(val / 127.0, num, chan) } } );
	case 
	{ species == \poly } {
		// MIDIdef.noteOn(\microOn, {|val num| this.noteOnFunction.(val, num)}, noteNum:range);
		//we need to set all the ccs for each note-on
		//so adding ccs asArray to params 
		//TODO - should this not be doNoteOn ??
		MIDIdef.noteOn(\microOn ++ name => _.asSymbol,  {|v n c| (
			type: \mk,
			mk:this,
			// amp: v/127,
			amp: v/127,
			params: ccs,
			midinote: n,
			latency:0,
			sustain: inf,
			channel:c
		).postln.play}, );
		// MIDIdef.noteOff(\microOff, {|vel, num| damperDown.postln; ( damperDown == false ).if{ keys[num].release }{ heldNotes.add(keys[num]) }});
		MIDIdef.noteOff(\microOff ++ name => _.asSymbol, {|val num chan| this.doNoteOff(num, offLatency, chan) }, );
		MIDIdef.cc(\microDamper ++ name => _.asSymbol,{|num| this.setDamper(num) }, 64);
		// Add CC 74 handling
		MIDIdef.cc(\microCC74 ++ name => _.asSymbol, {|val num chan| this.doCC74(val, chan) }, 74);

		// Add bend handling
		MIDIdef.bend(\microBend ++ name => _.asSymbol, {|val chan| this.doBend(val, chan) });
		MIDIdef.touch(\microTouch ++ name => _.asSymbol, {|val chan| this.doPressure(val, chan) });
		MIDIdef.polytouch(\microPoly ++ name => _.asSymbol, {|val num| this.doPoly(val, num)});
	}
	{ species == \mono } {
		down = List[];
		MIDIdef.noteOn(\microOn ++ name => _.asSymbol, {|v n c| 
			// this.doNoteOn(v/127, n, channel:c);
			this.doNoteOn(v, n, channel:c);
		});
		MIDIdef.noteOff(\microOff ++ name => _.asSymbol, {|vel num c| 
			this.doNoteOff(num, channel:c);
		});
		// MIDIdef.cc(\microDamper, {|num| (num == 127).if{ damperDown = true.postln }{ damperDown = false.postln; heldNotes.do(_.release); heldNotes = Set[] } }, 64);
		MIDIdef.polytouch(\microPoly ++ name => _.asSymbol, {|val num| monosynth.set(\poly, val)});
		//MPE
		MIDIdef.cc(\microCC74 ++ name => _.asSymbol, {|val num chan| this.doCC74(val, chan) }, 74);

		// Add bend handling
		///aaaak  should denominator be 16384
		MIDIdef.bend(\microBend ++ name => _.asSymbol, {|val chan| monosynth.set(\bend, val - 8192 /8192) });
		MIDIdef.touch(\microTouch ++ name => _.asSymbol, {|val chan|  this.doPressure(val, chan) });
	};
}
	unmonitor {
		active = false;
		[\microOn, \microOff, \microDamper, \microPoly].do{|i| MIDIdef(i ++ name => _.asSymbol).free}
	}
	cmdPeriod {
		this.unmonitor;
		this.clearVoiceState
	}
	clearVoiceState {
		case
		{ species == \poly } {
			keys = List[] ! 128;
			sounding = Set[];
			down = List[];
		}
		{ species == \mono } {
			keys = 0 ! 128;
			down = List[];
			downChannel = ();
			currentChannel = nil;
			monosynth = nil;
		};
		heldNotes = IdentitySet[];
		damperDown = false;
		modState = (bend: 0, poly: 0, pressure: 0, expr: 0);
	}
	/*
	 Tear this instance down. NOT `this.free` at the end — that IS this method, and
	 the old line recursed until the stack blew. unmonitor deliberately frees only
	 the note MIDIdefs (it also runs on Cmd-.), so the CC/bend/touch defs this
	 instance owns are freed here instead. \setClassCCs is shared by every instance,
	 so it is left alone.
	*/
	free {
		this.unmonitor;
		this.clearVoiceState;
		[\microCC, \microCC74, \microBend, \microTouch].do { |prefix|
			MIDIdef(prefix ++ name => _.asSymbol) !? (_.free)
		};
		CC.all[name] !? { |instanceCCs|
			instanceCCs.do { |cc|
				CC.active.remove(cc);
				cc.bus !? (_.free)
			};
			CC.all.removeAt(name)
		};
		all.removeAt(name);
		(current === this).if { current = nil };
		^this
	}

	/*
	 Per-key SynthDef split: `array` is a list of [defName, testFunc, paramEvent]
	 triples, where testFunc answers true for the midinotes that should sound
	 defName and paramEvent is merged into that voice's args. First match wins; a
	 nil testFunc is a catch-all, so it belongs last. A note matching nothing falls
	 back to this instance's own defName.

	 Inserts a \chooseDef step before \synth and REPLACES \synth with one that reads
	 e.def. Both steps must answer the EVENT: doNoteOn hands the chain's result to
	 register, and doNoteOff releases what register stored — the old version
	 answered a bare Synth and called register itself, so every note both
	 double-registered and hung. It also builds Synths, not Synth, because that is
	 what release/set are called on downstream.
	*/
	split { |array|
		var defNames, cases, paramEvents;
		# defNames, cases, paramEvents = array.flop;
		namedList.add( \chooseDef,
			{ |e|
				var i = cases.detectIndex { |test| test.isNil or: { test.value(e.num) } };
				i !? {
					e.def_(defNames[i]);
					e.splitParams_(paramEvents[i] ? ())
				};
				e
			},
			addAction: \addBefore,
			otherName: \synth
		);
		namedList.add( \synth,
			{ |e|
				e.silent.isNil.if {
					e.synths = Synths(
						e.def ? defName ? \default,
						[\freq, e.num.midicps, \amp, e.vel, \num, e.num]
						++ MicroKeys.prAsPairs(e.splitParams)
						++ MicroKeys.prAsPairs(e.params)
					)
				};
				e
			},
			addAction: \addAfter,
			otherName: \chooseDef
		);
		^this
	}
	/*
	 Fire one voice (note 40) through the chain to check a chain edit still answers a
	 playable event, and release it — the note bypasses doNoteOn, so nothing else
	 holds a reference to release it later. Answers the event.
	*/
	test {
		var e = try { this.noteOnFunction.(40, 40) };
		e !? { e[\synths] !? (_.release) };
		^e
	}
	//
	// auto-record items
	//

	recordMe {
		item.isNil.if{ item = MIDIItem.new( Date.getDate.stamp ) };
		item.record(this);
		^item
	}
	insertItem {
		var key = $\\ ++ $\\ ++ name;
		var string = "MIDIItem(\\\"%\\\").play(%)".format(item.name, key);
		Nvim.replace(string)
	}
	mono {
		var newInstance;
		// Remove the current instance from all dictionary temporarily
		all.removeAt(name);
		// Create new instance with mono species
		newInstance = this.class.new(name, synthFunc, species: \mono);
		// Copy over any additional state that might be needed
		newInstance.namedList = namedList.deepCopy;
		newInstance.tuningDeltas = tuningDeltas;
		newInstance.storedCCValues = storedCCValues;
		^newInstance;
	}
	poly {
		var newInstance;
		// Remove the current instance from all dictionary temporarily
		all.removeAt(name);
		// Create new instance with poly species
		newInstance = this.class.new(name, synthFunc, species: \poly);
		// Copy over any additional state that might be needed
		newInstance.namedList = namedList.deepCopy;
		newInstance.tuningDeltas = tuningDeltas;
		newInstance.storedCCValues = storedCCValues;
		^newInstance;

	}
	/*
	 Forward anything MicroKeys does not implement to the namedList. The test was
	 `respondsto` (lowercase t), which is not a selector — so it raised inside
	 doesNotUnderstand and NOTHING ever forwarded, and a plain typo on a MicroKeys
	 (`a.activate`) died with a message about respondsto instead of about itself.
	*/
	doesNotUnderstand { |selector ...args|
		namedList.respondsTo(selector).if{
			^Message(namedList, selector, args).value
		};
		^this.superPerformList(\doesNotUnderstand, selector, args)
	}
}

// A MicroKeys that forwards everything to a hosted VST instrument. It keeps the
// MicroKeys front end (MIDIItem.play, \mi2, \mk/\setCC/\setBend/... event types,
// monitor() for live MIDI, tuning + velCurve) but routes each note/CC/bend/pedal
// to `controller.midi` (a VSTPluginMIDIProxy) rather than making server Synths —
// so the plugin owns voice allocation and sustain. Microtonal tuning survives via
// the proxy's fractional-note detune (note.frac * 100 cents).
// `controller` may be a VSTPluginController or a VSTI; a VSTI is dereferenced
// lazily at note time (prMidi), so it works even when the plugin is still opening
// (VSTI:init forks) and survives Cmd-. (which gives the VSTI a fresh controller).
VSTKeys : MicroKeys {
	var <>controller;

	*vst { |name controller|
		var inst;
		// tolerate MicroKeys.vst(controller) with the name omitted
		(name.isKindOf(Symbol).not and: { name.notNil }).if { controller = name; name = nil };
		name = name ?? { ("vstKeys_" ++ UniqueID.next).asSymbol };
		// make sure we get a VSTKeys, not a plain MicroKeys previously cached under this name
		(all[name].notNil and: { all[name].class !== VSTKeys }).if { all.removeAt(name) };
		inst = this.new(name);              // poly MicroKeys; registered in `all` by name
		inst.controller = controller;
		^inst
	}

	// Run the namedList minus its terminal \synth step, so tuning / velCurve /
	// range / params still shape the note. Returns the transformed event (e.num
	// may be fractional for microtuning; e.vel is 0..1; e.silent set if out of range).
	prShape { |amp midinote channel params|
		var pipe = namedList.deepCopy;
		pipe.removeAt(\synth);
		^pipe.reverse.inject(I.d, { |i j| try { i <> j } }).(amp, midinote, channel, nil, params)
	}
	// Same tuning delta the \tuning step applies, so noteOff's pitch matches noteOn's.
	prTuned { |midinote| ^midinote + (tuningDeltas.wrapAt(midinote) ? 0) }
	prMidi {
		var ctl = controller.isKindOf(VSTI).if { controller.controller } { controller };
		ctl.isNil.if { "%: VST controller not ready — note dropped".format(name).warn };
		^ctl !? _.midi
	}

	doNoteOn { |amp midinote params silent channel = 0|
		var e;
		silent.notNil.if { ^this };
		e = this.prShape(amp, midinote, channel, params);
		(e.notNil and: { e.silent.isNil }).if {
			this.prMidi !? _.noteOn(channel ? 0, e.num, (e.vel * 127).clip(1, 127))
		}
	}
	doNoteOff { |midinote latency = 0 channel = 1|
		Server.default.makeBundle(latency, {
			this.prMidi !? _.noteOff(channel ? 0, this.prTuned(midinote))
		})
	}
	doCC { |val cc chan = 1|                       // val 0..1 (matches \setCC)
		ccs.put(cc.asSymbol, val);
		this.prMidi !? _.control(chan ? 0, cc.asInteger, (val * 127).round.clip(0, 127))
	}
	doCC74 { |val chan = 1|                         // \setCC74 passes control * 127
		this.prMidi !? _.control(chan ? 0, 74, val.round.clip(0, 127))
	}
	doPressure { |val chan = 1|                     // \setPressure passes control * 127
		this.prMidi !? _.touch(chan ? 0, val.round.clip(0, 127))
	}
	doBend { |val chan = 1|                          // \setBend passes control * 16383 + 8192
		this.prMidi !? _.bend(chan ? 0, val.round.clip(0, 16383))
	}
	doPoly { |val num|
		this.prMidi !? _.polyTouch(0, num, val.round.clip(0, 127))
	}
	setDamper { |num|                                 // forward CC64; the plugin holds notes
		damperDown = num >= 64;
		this.prMidi !? _.control(0, 64, num.asInteger.clip(0, 127))
	}
}

+ Symbol {
	monitor {
		MicroKeys(this).monitor
	}
}
/*
MicroKeys({|e|Synth(\default,[\freq,e.num.midicps,\pan,e.vel*2-1])}).tuning_(\partch).play
(
a=MicroKeys().tuning_(\pythagorean).simplePlay(\stringyy);
a=MicroKeys().tuning_(\partch).range_((60..128)).simplePlay(\default)
)

a=MicroKeys().tuning_(\partch).velCurve_(2).simplePlay(\default)
a=MicroKeys().tuning_(\kirnberger).velCurve(2).simplePlay(\default)
a=MicroKeys().tuning_(\sept2).velCurve_(2,[0.1,0.1]).simplePlay(\default)

Env.new([0,1],[1],[-1.5]).at(0.5)
Tuning
*/
 

