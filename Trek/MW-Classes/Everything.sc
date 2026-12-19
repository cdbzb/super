/* Everything — a small library of named things (MIDIItems, tempo maps, players...)
   shared across org blocks, loaded from a plain .scd instead of the class library,
   so editing it needs a re-tangle + Everything.load, never a recompile.

   The file (default ~/tank/super/Library/everything.scd, tangled from
   everything.org) must EVALUATE TO an Event of categories, each an Event of items:

	   (
		   midiItems: (
			   pianoGrooveLoop: { MIDIItem.fromFile(Directories.tourBox +/+ "x.mid") }
		   ),
		   tempoMaps: ( ... )
	   )

   A Function item is a recipe: built on first access, then cached until the next
   load/rebuild. So the file loads fast and never touches the server; anything
   needing buses or a booted server builds when first asked for. Any other value is
   used as is. To store a Function AS the item, wrap it: { { |x| x + 1 } }.

	   Everything.load                      // (re)read the file, drop the cache
	   Everything.midiItems.pianoGrooveLoop // category + name
	   Everything.pianoGrooveLoop           // name only, if unique across categories
	   Everything.at(\midiItems, \pianoGrooveLoop)
	   Everything.rebuild(\pianoGrooveLoop) // drop one cached build
	   Everything.ls                        // categories and names; * = built

   First access auto-loads if nothing is loaded. A real class method wins over an
   item of the same name (load, clear, at, ls, name, path...), so don't use those as
   item names — Everything.at(\name) always works.
*/
Everything {
	classvar path, <lib, cache;

	// defaults are lazy rather than in *initClass: a failing initClass elsewhere in
	// the tree can leave classvars nil (seen 2026-11-28)
	*path { ^path ?? { path = "~/tank/super/Library/everything.scd".standardizePath } }
	*prCache { ^cache ?? { cache = IdentityDictionary.new } }
	*path_ { |p| path = p !? { p.standardizePath } }

	*load { |aPath|
		var result;
		aPath !? { path = aPath.standardizePath };
		path = this.path;
		File.exists(path).not.if {
			"Everything.load: no file at % — tangle everything.org first".format(path).warn; ^nil
		};
		result = path.load;
		result.isKindOf(Dictionary).not.if {
			"Everything.load: % must evaluate to an Event of categories, got %"
				.format(path, result.class).warn; ^nil
		};
		lib = result;
		cache = IdentityDictionary.new;
		^this
	}

	*clear { lib = nil; cache = IdentityDictionary.new }

	*prLib { lib.isNil.if { this.load }; ^lib ? () }

	*categories { ^this.prLib.keys.asArray.sort }

	*keysIn { |category| ^(this.prLib[category] ? ()).keys.asArray.sort }

	// at(name) searches every category; at(category, name) is exact
	*at { |a, b|
		var category, name, hits;
		b.isNil.if {
			name = a.asSymbol;
			hits = this.categories.select { |c| this.prLib[c].includesKey(name) };
			case
			{ hits.isEmpty } {
				"Everything: no item % (categories: %)".format(name.cs, this.categories).warn; ^nil
			}
			{ hits.size > 1 } {
				"Everything: % is in several categories (%) — use Everything.at(category, %)"
					.format(name.cs, hits, name.cs).warn; ^nil
			};
			category = hits[0]
		} {
			category = a.asSymbol;
			name = b.asSymbol
		};
		^this.prResolve(category, name)
	}

	*prResolve { |category, name|
		var items = this.prLib[category], raw, built;
		items.isNil.if { "Everything: no category %".format(category.cs).warn; ^nil };
		items.includesKey(name).not.if {
			"Everything: no item % in %".format(name.cs, category.cs).warn; ^nil
		};
		raw = items[name];
		raw.isKindOf(Function).not.if { ^raw };
		cache = this.prCache;
		cache[category] = cache[category] ?? { IdentityDictionary.new };
		^cache[category][name] ?? {
			built = raw.value;        // an error here leaves nothing cached
			cache[category][name] = built;
			built
		}
	}

	*isBuilt { |category, name| ^(this.prCache[category] !? { |c| c.includesKey(name) }) ? false }

	// drop cached builds: one name (any category), a category+name, or everything
	*rebuild { |a, b|
		case
		{ a.isNil } { cache = IdentityDictionary.new }
		{ b.notNil } { this.prCache[a.asSymbol] !? { |c| c.removeAt(b.asSymbol) } }
		{ this.prCache.do { |c| c.removeAt(a.asSymbol) } }
	}

	*ls {
		this.categories.do { |c|
			c.postln;
			this.keysIn(c).do { |k|
				"\t%%".format(this.isBuilt(c, k).if { "*" } { " " }, k).postln
			}
		}
	}

	*doesNotUnderstand { |selector ...args|
		// setters and anything with args aren't lookups
		(args.isEmpty and: { selector.isSetter.not }).if {
			this.prLib.includesKey(selector).if { ^EverythingCategory(selector) };
			this.categories.any { |c| this.prLib[c].includesKey(selector) }.if {
				^this.at(selector)
			}
		};
		^super.doesNotUnderstand(selector, *args)
	}
}

// Everything.midiItems — a view onto one category; .name or .at(\name) builds it
EverythingCategory {
	var <category;

	*new { |category| ^super.newCopyArgs(category) }

	at { |name| ^Everything.at(category, name) }
	keys { ^Everything.keysIn(category) }
	ls { this.keys.do { |k| "%%".format(Everything.isBuilt(category, k).if { "*" } { " " }, k).postln } }

	doesNotUnderstand { |selector ...args|
		(args.isEmpty and: { selector.isSetter.not }
			and: { Everything.keysIn(category).includes(selector) }).if {
			^Everything.at(category, selector)
		};
		^super.doesNotUnderstand(selector, *args)
	}

	printOn { |stream| stream << "Everything." << category << " " << this.keys }
}
