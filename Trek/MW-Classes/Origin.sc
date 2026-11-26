/*
 Origin: where a named object was built, recorded as kind + name -> file + line.

 A constructor that claims a name calls Origin.stamp(obj, \EventList, name)
 (the kind is the class name that owns the namespace, see Block.sc *blockClass). The location
 comes from the code being interpreted:
   - an org-aware send from nvim (nvim/lua/super/scnvim_org.lua) ends its last line with
     "// @origin <path>:<line>". The interpreter preProcessor installed here reads
     it into Origin.context before the code compiles;
   - otherwise (a .load'ed file, a send without the marker) it falls back to
     thisProcess.nowExecutingPath, with no line.
 A file .load'ed from inside a marked send has its own nowExecutingPath, which
 wins over the send's context: the object was built in that file.

 The context is good only for the interpreter entry that read it (same main-thread
 logical time), so a MIDI/OSC callback or a routine running later is never
 attributed to the last block sent.

 Each stamp that has a line (an org send) is reported to nvim (nvim/lua/super/origin.lua),
 which adds "kind:name" to the enclosing heading's :SC_DEFINES: property. The
 drawer, not the stored line, is the durable anchor: lines drift with edits and
 refiles. Drawers are a jump index only (MicroKeys, helper lists built inside
 another block); running code goes through named blocks (Block.sc).

 Opening is nvim's job: open calls origin.lua's M.open, which hands off to
 M.open_name, the same lookup <localleader>ed uses (#+NAME: block, drawer, then
 this Origin's path:line, then the EventList regex search). Every call into nvim goes through
 *prLua, whose first argument names the origin.lua function.

   Origin(\groove)              // first Origin named \groove, any kind
   Origin(\groove, \EventList).open    // jump to its block in nvim
   Origin.all[\EventList].keys         // every EventList with a known origin
*/
Origin {
	classvar <all, <context, <>notify = true;
	classvar prevPre, preFunc, orgFiles, rgPath;
	var <kind, <name, <path, <line, <object;

	*initClass {
		all = IdentityDictionary.new;
		preFunc = { |code, interp|
			/* compileFile (every .load) runs the preProcessor too. Only a top-level
			   send passes the interpreter's own cmdLine object; a loaded file's
			   text must not reset the context of the block that loaded it. */
			(code === interp.cmdLine).if { Origin.prRead(code) };
			prevPre.notNil.if { prevPre.value(code, interp) } { code }
		};
		StartUp.add { Origin.install };
	}

	/* Install the preProcessor, chaining whatever was already there (Steno,
	   AlgaLib). Safe to call again after another quark replaced it. */
	*install {
		var interp = thisProcess.interpreter;
		(interp.preProcessor !== preFunc).if {
			prevPre = interp.preProcessor;
			interp.preProcessor = preFunc
		}
	}

	*new { |name, kind|
		^kind.notNil.if { this.at(kind, name) } { this.named(name).first }
	}

	*at { |kind, name|
		var d = all[kind.asSymbol];
		^d !? { d[name.asSymbol] }
	}

	/* every Origin for name, any kind */
	*named { |name|
		name = name.asSymbol;
		^all.values.collect { |d| d[name] }.reject(_.isNil)
	}

	/* [path, line] of the code running now (line nil when unknown), or nil */
	*here {
		var exec = thisProcess.nowExecutingPath;
		var ctx = this.prLiveContext;
		exec = exec !? { exec.standardizePath };
		ctx.isNil.if { ^exec !? { [exec, nil] } };
		^(exec.isNil or: { this.prSameFile(exec, ctx[\path]) }).if {
			[ctx[\path], ctx[\line]]
		} {
			[exec, nil]
		}
	}

	*stamp { |obj, kind, name|
		var loc, o, d;
		name.isNil.if { ^nil };
		loc = this.here;
		loc.isNil.if { ^nil };
		o = super.new.prInit(kind.asSymbol, name.asSymbol, loc[0], loc[1], obj);
		d = all[o.kind];
		d.isNil.if { d = IdentityDictionary.new; all[o.kind] = d };
		d[o.name] = o;
		(notify and: { o.line.notNil }).if { o.prNotifyStamped };
		^o
	}

	token { ^"%:%".format(kind, name) }

	open {
		this.class.prLua("open", [path, line ? 0, this.token, name.asString])
	}

	printOn { |stream|
		stream << "Origin(" << this.token << ", " << path;
		line !? { stream << ":" << line };
		stream << ")"
	}

	prInit { |aKind, aName, aPath, aLine, anObject|
		kind = aKind; name = aName; path = aPath; line = aLine; object = anObject
	}

	prNotifyStamped {
		this.class.prLua("stamped", [path, line, this.token])
	}

	/* Parse a trailing "// @origin <path>:<line>" marker. Every marked or unmarked
	   cmdLine resets the context, so a stale one never outlives its send. */
	*prRead { |code|
		var i, spec, colon, ln;
		context = nil;
		code.isString.not.if { ^this };
		i = code.findBackwards("// @origin ");
		i.isNil.if { ^this };
		spec = code.copyToEnd(i + 11);
		while { spec.size > 0 and: { spec.last.isSpace } } { spec = spec.drop(-1) };
		colon = spec.findBackwards(":");
		colon.isNil.if { ^this };
		ln = spec.copyToEnd(colon + 1);
		(ln.size > 0 and: { ln.every(_.isDecDigit) }).if {
			context = (
				path: spec.copyFromStart(colon - 1).standardizePath,
				line: ln.asInteger,
				thread: thisThread,
				seconds: thisThread.seconds
			)
		}
	}

	*prLiveContext {
		^context !? {
			((thisThread === context[\thread]) and: { thisThread.seconds == context[\seconds] }).if {
				context
			}
		}
	}

	/* nowExecutingPath during an org send is the org buffer's own path (scnvim's
	   Document); compare loosely so a different spelling of the same file still
	   counts as "this send", while a .load'ed .scd does not. */
	*prSameFile { |a, b|
		^(a == b) or: { PathName(a).fileName == PathName(b).fileName }
	}

	/* ------------------------------------------------------------ org files

	   The org files Block.sc searches on DISK with rg (keep in step with nvim's
	   org_refile_targets: a block refiled anywhere is still found). Disk, not
	   nvim's buffer: unsaved edits to org.org are not seen. Running blocks is
	   Block.sc's job; *within and the pr helpers below serve it. */

	*orgFiles {
		^orgFiles ?? { orgFiles = [
			"~/home/org_roam_files/*.org", "~/home/org_roam_files/office/*.org"
		] }
	}
	*orgFiles_ { |patterns| orgFiles = patterns }

	*rgPath {
		^rgPath ?? {
			rgPath = ["/opt/homebrew/bin/rg", "/usr/local/bin/rg"].detect { |p| File.exists(p) } ? "rg"
		}
	}

	*prOrgFileList {
		^this.orgFiles.collect { |p| p.standardizePath.pathMatch }.flatten
			.reject { |f| f.contains("archive") }
	}

	/* Evaluate func as if sent from path:line: stamps land there; the previous
	   context and nowExecutingPath come back afterwards (nested loads). */
	*within { |path, line, func|
		var prevCtx = context, prevExec = thisProcess.nowExecutingPath;
		context = (path: path.standardizePath, line: line,
			thread: thisThread, seconds: thisThread.seconds);
		thisProcess.nowExecutingPath = path.standardizePath;
		^func.protect {
			context = prevCtx;
			thisProcess.nowExecutingPath = prevExec
		}
	}

	*prStars { |str|
		var n = 0;
		while { (n < str.size) and: { str[n] == $* } } { n = n + 1 };
		^((n > 0) and: { str.size > n } and: { str[n] == Char.space }).if { n }
	}

	*prTrimLeft { |str|
		var n = 0;
		while { (n < str.size) and: { str[n].isSpace } } { n = n + 1 };
		^str.copyToEnd(n)
	}

	*prIsSC { |lowLine|
		var lang = lowLine.copyToEnd(11).split($ ).reject(_.isEmpty).first;
		^#["supercollider", "sclang", "sc"].includesEqual(lang)
	}


	*prLua { |fn, args|
		var nv = \SCNvim.asClass;
		nv.isNil.if { ^"Origin: SCNvim not available".warn };
		nv.luaeval("require('super.origin').%(%)".format(fn,
			args.collect { |a|
				/* control characters: a raw newline ends the Lua string literal, and
				   SCNvim.sendJSON passes tabs through raw, which nvim's JSON decoder
				   rejects (E474). Send them as Lua escapes. */
				a.isString.if {
					a.asCompileString.replace("\n", "\\n").replace("\t", "\\t").replace("\r", "\\r")
				} { a.asString }
			}.join(", ")))
	}
}

/* Per-kind accessors. The Origin.stamp calls themselves stay in each class's
   constructor path (EventList:prStampSource, MicroKeys *new): overriding those
   from here would be an extension overwrite. */
+ EventList {
	origin { ^Origin.at(\EventList, name) }
}

+ MicroKeys {
	origin { ^Origin.at(\MicroKeys, name) }
}
