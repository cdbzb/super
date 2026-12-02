{ |kind, name, path|
	var cls, obj, out, seen, argStr, owners, firstArgs, ok, fn, failed = false;
	ok = { |m| var str = m.name.asString; str[0].isLower and: { str.beginsWith("pr").not or: { str[2].isNil or: { str[2].isUpper.not } } } };
	argStr = { |m|
		var names = (m.argNames ?? { [] }).asArray.drop(1);
		var pf = m.prototypeFrame;
		var args = names.collect { |a, i|
			var d = pf !? { pf[i + 1] };
			a.asString ++ if(d.notNil) { ": " ++ d.asCompileString.keep(24) } { "" }
		};
		if(m.varArgs and: { args.size > 0 }) { args[args.size - 1] = "..." ++ args.last };
		args.join(", ")
	};
	kind = kind.asSymbol;
	path = path.asString;
	cls = case
		{ kind == 'class' } { name.asSymbol.asClass !? { |c| c.class } }
		{ kind == 'lit' } { name.asSymbol.asClass }
		{ kind == 'env' } { obj = currentEnvironment.at(name.asSymbol); obj !? { obj.class } }
		{ kind == 'ivar' } { obj = thisProcess.interpreter.perform(name.asSymbol); obj !? { obj.class } }
		{ kind == 'eval' } {
			fn = name.compile;
			if(fn.isNil) { failed = true; nil } {
				try { obj = fn.value; obj.class } { |err| err.reportError; failed = true; nil }
			}
		}
		{ nil };
	out = List.new;
	seen = IdentitySet.new;
	if(failed) { out.add("#!") } {
	if(cls.notNil) {
		([cls] ++ cls.superclasses).do { |c, depth|
			c.methods.do { |m|
				if(ok.(m) and: { seen.includes(m.name).not }) {
					seen.add(m.name);
					out.add([m.name, c.name, argStr.(m), depth].join(9.asAscii))
				}
			}
		};
		out.addFirst("#" ++ cls.name)
	} {
		owners = IdentityDictionary.new;
		firstArgs = IdentityDictionary.new;
		Class.allClasses.do { |c|
			if(c.isMetaClass.not) {
				c.methods.do { |m|
					if(ok.(m)) {
						owners[m.name] = (owners[m.name] ?? { List.new }).add(c.name);
						if(firstArgs[m.name].isNil) { firstArgs[m.name] = argStr.(m) }
					}
				}
			}
		};
		owners.keysValuesDo { |k, v|
			out.add([k, if(v.size > 3) { v.keep(3).join(" ") ++ " +" ++ (v.size - 3) } { v.join(" ") }, firstArgs[k], 99].join(9.asAscii))
		};
		out.addFirst("#?")
	}
	};
	File.use(path, "w", { |fh| out.do { |l| fh.write(l); fh.write(10.asAscii) } });
	path
}
