/*
 Block: an org src block run as a function.

 An org src block named with #+NAME: is one SC function: its whole body is
 compiled as a single function body (one outer paren region, or none), the way
 one ,. send is. Block(\name).value runs it and answers its last value.

   #+NAME: EventList:groove
   #+BEGIN_SRC supercollider
   (
   EventList(\groove).clear.use { |e| ... }
   )
   #+END_SRC

 Names are Class:name, the class that owns the namespace (*blockClass: a
 VSTKeys block is MicroKeys:x), so an EventList and a MicroKeys may share a name.
 Plain names (#+NAME: setupBuses) are for untyped blocks and procedures.

   EventList.block(\groove)       // run EventList:groove if needed, answer the list
   MicroKeys.block(\harp)
   EventList(\foo).makeBlock      // put a new EventList:foo block in nvim register d
   EventList.openBlock(\groove)   // jump to EventList:groove in nvim
   EventList(\groove).openBlock   // the same, from the object
   EventList.anon.makeBlock(\bar) // anon lists need a name

   Block('EventList:groove').value // the same, untyped: answers whatever it returns
   Block(\setupBuses).run          // always run (procedures: buses, monitor, MyFree)
   Block(\setupBuses).open         // jump to it in nvim
   Block(\setupBuses).stale        // has the text changed since the last run?

 The cache is keyed by the block's text, so editing (and saving) a block makes
 the next .value run it again: no force flags, no stale /tmp copies.

 The block runs inside Origin.within, so anything it builds is stamped at the
 block's org location (its heading's :SC_DEFINES: drawer).

 A name defined twice resolves to the copy sharing the deepest heading with
 the caller (the running block, or the ,. send's line), with a warning; with
 no caller location or a tie, the first copy. This only picks which TEXT runs:
 the list it builds is still the one global EventList(\name).

 Source is read from disk (Origin.orgFiles): save the org file first.
 Error line numbers count from the block's first body line (see .line).
*/
Block {
	classvar <all;
	var <name, <path, <line, <code, <ranHash, <cached, <runs = 0;

	*initClass { all = IdentityDictionary.new }

	*new { |name|
		var b;
		name = name.asSymbol;
		b = all[name];
		b.isNil.if { b = super.new.prInit(name); all[name] = b };
		^b
	}

	/* Every #+NAME: name line in the org files: (path:, line:) */
	*findNames { |name|
		var files = Origin.prOrgFileList, rx, out;
		files.isEmpty.if { ^[] };
		/* names are case-sensitive (\\groove is not \\Groove); the keyword is not */
		rx = "^\\s*#\\+[Nn][Aa][Mm][Ee]:\\s*%\\s*$".format(name);
		out = "% --no-heading --with-filename -n --no-messages -e % %".format(
			Origin.rgPath.shellQuote, rx.shellQuote,
			files.collect(_.shellQuote).join(" ")).unixCmdGetStdOut;
		^out.split($\n).reject(_.isEmpty).collect { |l|
			var parts = l.split($:);
			(path: parts[0], line: parts[1].asInteger)
		}
	}

	/* Every #+NAME: value in the org files. */
	*allNames {
		var files = Origin.prOrgFileList, out;
		files.isEmpty.if { ^[] };
		out = "% --no-heading --no-filename -o -r '$1' --no-messages -e % %".format(
			Origin.rgPath.shellQuote, "^\\s*#\\+[Nn][Aa][Mm][Ee]:\\s*(\\S+)\\s*$".shellQuote,
			files.collect(_.shellQuote).join(" ")).unixCmdGetStdOut;
		^out.split($\n).reject(_.isEmpty).asSet.asArray.sort
	}

	/* Closest existing name in the same namespace (same "Class:" prefix, or
	   none), or nil when nothing is close. */
	*suggest { |name|
		var str = name.asString, prefix, pool, best, bestD = inf;
		prefix = str.indexOf($:) !? { |i| str.copyFromStart(i) } ? "";
		pool = this.allNames.select { |n|
			(n.indexOf($:) !? { |i| n.copyFromStart(i) } ? "") == prefix
		};
		pool.do { |n| var d = n.editDistance(str); (d < bestD).if { bestD = d; best = n } };
		^(bestD <= (str.size - prefix.size).max(3).div(3)).if { best }
	}

	/* The src block after #+NAME: at 1-based nameLine: (line:, code:) or nil.
	   Only #+ keyword lines (#+HEADER: etc.) may sit between the two. */
	*prBlockAfter { |lines, nameLine|
		var i = nameLine, low, body;
		while { i < lines.size } {
			low = Origin.prTrimLeft(lines[i]).toLower;
			body.isNil.if {
				low.beginsWith("#+begin_src").if {
					Origin.prIsSC(low).not.if { ^nil };
					body = List[]
				} {
					low.beginsWith("#+").not.if { ^nil }
				};
				i = i + 1
			} {
				low.beginsWith("#+end_src").if {
					^(line: i - body.size + 1, code: body.join("\n"))
				};
				body.add(lines[i]);
				i = i + 1
			}
		};
		^nil
	}

	/* Duplicate names resolve like lexical scope: the hit sharing the deepest
	   org heading with the caller (Origin.here: the running block, or the line
	   a ,. send came from) wins. Answers (hit:, heading:) or nil — no caller
	   location, no hit in the caller's file, no shared heading, or a tie at the
	   deepest level — and the caller falls back to the first hit. */
	*prNearest { |hits|
		var here = Origin.here, lines, depths, best;
		(here.isNil or: { here[1].isNil }).if { ^nil };
		hits.any { |h| Origin.prSameFile(h[\path].standardizePath, here[0]) }.not.if { ^nil };
		lines = File.readAllString(here[0]).split($\n);
		depths = hits.collect { |h|
			Origin.prSameFile(h[\path].standardizePath, here[0]).if {
				this.prShared(lines, here[1], h[\line])
			} { [0, nil] }
		};
		best = depths.collect(_[0]).maxItem;
		((best == 0) or: { depths.count { |d| d[0] == best } > 1 }).if { ^nil };
		best = depths.detectIndex { |d| d[0] == best };
		^(hit: hits[best], heading: Origin.prTrimLeft(lines[depths[best][1]].copyToEnd(depths[best][0])))
	}

	/* Org headings enclosing 1-based line, innermost first: [[0-based index, level], ...] */
	*prAncestors { |lines, line|
		var out = List[], min = inf, i = (line - 1).min(lines.size - 1), s;
		while { (i >= 0) and: { min > 1 } } {
			s = Origin.prStars(lines[i]);
			(s.notNil and: { s < min }).if { out.add([i, s]); min = s };
			i = i - 1
		};
		^out
	}

	/* Deepest heading enclosing both 1-based lines: [level, 0-based index], or [0, nil] */
	*prShared { |lines, a, b|
		var bs = this.prAncestors(lines, b).collect(_[0]);
		this.prAncestors(lines, a).do { |h| bs.includes(h[0]).if { ^[h[1], h[0]] } };
		^[0, nil]
	}

	prInit { |aName| name = aName }

	/* Re-read the block from disk. Answers true when found; warn: false for a
	   lookup that has its own fallback (EventList.load). */
	locate { |warn = true|
		var hits = this.class.findNames(name), hit, b, near;
		hits.isEmpty.if {
			warn.if {
				"Block: no #+NAME: % in Origin.orgFiles%".format(name,
					this.class.suggest(name) !? { |s| " — did you mean %?".format(s) } ? "").warn
			};
			^false
		};
		hit = hits[0];
		(hits.size > 1).if {
			near = this.class.prNearest(hits);
			near.notNil.if {
				hit = near[\hit];
				"Block: #+NAME: % appears % times, using the one sharing heading \"%\" with the caller: %:%"
					.format(name, hits.size, near[\heading], hit[\path], hit[\line]).warn
			} {
				"Block: #+NAME: % appears % times, using the first: %".format(name, hits.size,
					hits.collect { |h| "%:%".format(h[\path], h[\line]) }.join(", ")).warn
			}
		};
		b = this.class.prBlockAfter(File.readAllString(hit[\path]).split($\n), hit[\line]);
		b.isNil.if {
			"Block: #+NAME: % at %:% is not followed by a supercollider src block"
				.format(name, hit[\path], hit[\line]).warn;
			^false
		};
		path = hit[\path].standardizePath;
		line = b[\line];
		code = b[\code];
		^true
	}

	source { this.locate; ^code }

	stale { this.locate.not.if { ^true }; ^code.hash != ranHash }

	/* Run unless the cached value came from this exact text. */
	value { |force = false|
		var func, result;
		this.locate.not.if { ^cached };
		(force.not and: { ranHash.notNil } and: { code.hash == ranHash }).if { ^cached };
		func = code.compile;
		func.isNil.if {
			"Block: % at %:% does not compile (error lines count from that line)"
				.format(name, path, line).warn;
			^cached
		};
		result = Origin.within(path, line, func);
		runs = runs + 1;
		ranHash = code.hash;
		cached = result;
		^result
	}

	run { ^this.value(true) }

	/* Forget the cached value; the next .value runs the block. */
	reset { ranHash = nil; cached = nil }

	open {
		(path.isNil).if { this.locate };
		Origin.prLua("open_block", [path ? "", line ? 0, name.asString])
	}

	printOn { |stream|
		stream << "Block(" << name;
		path !? { stream << ", " << path.basename << ":" << line };
		stream << ")"
	}
}

/* Typed access: Class.block(\name) runs the Class:name block and answers the
   object, checked against the class. makeBlock writes a new block for an
   object into nvim register d (paste with "dp), the register KS recording uses. */
+ Object {
	/* The class whose registry owns the name; subclasses share it. */
	*blockClass { ^this }
	*blockName { |name| ^"%:%".format(this.blockClass.name, name).asSymbol }
	/* What the block built, when its last value is something else (a trailing
	   .play, nil): the registry entry under that name. */
	*prBlockFallback { |name| ^nil }
	/* "\\%".format drops the backslash: build symbols with ++ */
	*blockTemplate { |name, obj| ^this.blockClass.name.asString ++ "(\\" ++ name ++ ")" }

	*block { |name, force = false|
		var b = Block(this.blockName(name)), r;
		b.locate.not.if { ^nil };
		r = b.value(force);
		r.isKindOf(this.blockClass).if { ^r };
		^this.prBlockFallback(name) ?? {
			"%.block(%): % answered %, expected %".format(this.name, name.asSymbol.cs, b, r.class.name,
				this.blockClass.name).warn;
			nil
		}
	}

	/* Jump to the Class:name block in nvim: EventList.openBlock(\groove) */
	*openBlock { |name|
		var b = Block(this.blockName(name));
		b.locate.not.if {
			^("% has no block; make one with %(".format(b.name, this.name)
				++ "\\" ++ name ++ ").makeBlock").warn
		};
		^b.open
	}

	/* The name a block for this object goes under; nil when it has none. */
	blockName { ^this.tryPerform(\name) }

	/* EventList(\groove).openBlock */
	openBlock {
		var n = this.blockName;
		n.isNil.if { ^"openBlock: % has no name it can be found by".format(this).warn };
		^this.class.blockClass.openBlock(n)
	}

	makeBlock { |newName|
		var cls = this.class.blockClass, n = newName ? this.blockName, full, text;
		n.isNil.if {
			^("makeBlock: % has no name it can be found by; pass one: ".format(this)
				++ ".makeBlock(\\name)").warn
		};
		full = cls.blockName(n);
		Block.findNames(full).notEmpty.if {
			"makeBlock: % already exists; opening it".format(full).warn;
			^Block(full).open
		};
		text = "#+NAME: %\n#+BEGIN_SRC supercollider\n(\n%\n)\n#+END_SRC\n"
			.format(full, cls.blockTemplate(n, this));
		Origin.prLua("set_register", ["d", text]);
		"makeBlock: % in register d (\"dp to paste)".format(full).postln;
	}
}

+ EventList {
	*prBlockFallback { |name| ^this.all[name.asSymbol] }
	*blockTemplate { |name, obj| ^"EventList(\\" ++ name ++ ").clear.use { |e|\n\t\n}" }
	/* anon lists have a name but cannot be found by it */
	blockName { ^(EventList.all[name] === this).if { name } }
}

+ MicroKeys {
	*blockClass { ^MicroKeys }
	*prBlockFallback { |name| ^this.all[name.asSymbol] }
	*blockTemplate { |name, obj|
		var synth = obj !? { obj.synthFunc };
		^synth.isKindOf(Symbol).if {
			"MicroKeys(\\" ++ name ++ ", \\" ++ synth ++ ")"
		} {
			"MicroKeys(\\" ++ name ++ ", \\synthName)"
		}
	}
}
