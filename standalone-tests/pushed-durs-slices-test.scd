// Headless test: a multi-`when` add carrying durs: (one name, several slices) nested
// under followTrack gets each slice's OWN spans on the parent clock — not the last
// slice's for all of them (they used to collide on the name).
// Pure language — no server needed.
// Run: /Applications/SuperCollider.app/Contents/MacOS/sclang standalone-tests/pushed-durs-slices-test.scd
(
var h = (thisProcess.nowExecutingPath.dirname +/+ "test-helpers.scd").load;
var assert = h[\assert];
var hits, child, parent, run, near, expect;

"== pushed durs per slice ==".postln;

near = { |a, b| (a.size == b.size) and: { [a, b].flop.every { |p| (p[0] - p[1]).abs < 1e-6 } } };
run = { |list|
	hits = List[];
	list.prepare(100, 0).do { |i| i[\send].value };
	hits.asArray.sort { |a, b| a[0] < b[0] }
};

child = EventList.anon.use { |e|
	\mo.add([0, 8, 16], newType: \func, durs: [[1, 1]],
		got: { |e| EventList.pushedDurs },  // one arg: lazy per slice (zero-arg resolves at add)
		func: { |ev| hits.add([ev[\when], ev[\got]]) });
	\solo.add(4, newType: \func, durs: [[2]],
		got: { |e| EventList.pushedDurs },  // one arg: lazy per slice (zero-arg resolves at add)
		func: { |ev| hits.add([ev[\when], ev[\got]]) });
};

// parent clock: 0.5 s/beat for 0..8, 1 s/beat for 8..16, 0.25 s/beat for 16..24
parent = EventList.anon.use { |e|
	e.tempoMap = AnchorMap([0, 8, 16, 24], [0, 4, 12, 14], \beat, \sec);
	e.add(0, eventList: child, followTrack: true);
};

// expected spans by child beat (compared flat: a slice's durs may be [..] or [[..]])
expect = { |table, when| table.detect { |p| (p[0] - when).abs < 1e-6 } !? (_[1]) };

run.(parent).do { |r|
	var want = expect.([[0, [0.5, 0.5]], [4, [1.0]], [8, [1, 1]], [16, [0.25, 0.25]]], r[0]);
	assert.(want.notNil and: { near.(r[1].asArray.flat, want) },
		"followTrack slice at %: % (want %)".format(r[0], r[1], want));
};
assert.(hits.size == 4, "all four events fired (got %)".format(hits.size));

// own clock (no followTrack): nothing pushed, each slice reads its own ~secsFor
parent = EventList.anon.use { |e|
	e.tempoMap = AnchorMap([0, 8, 16, 24], [0, 4, 12, 14], \beat, \sec);
	e.add(0, eventList: child);
};
run.(parent).do { |r|
	var want = expect.([[0, [1, 1]], [4, [2]], [8, [1, 1]], [16, [1, 1]]], r[0]);
	assert.(want.notNil and: { near.(r[1].asArray.flat, want) },
		"own clock slice at %: % (want %)".format(r[0], r[1], want));
};

// a hand-built bundle (name -> bare Array) still reads
hits = Environment.make { ~name = \x; ~when = 3; ~parentDurs = (x: [[9, 9]]) }
	.use { EventList.pushedDurs };
assert.(hits == [[9, 9]], "bare Array bundle still read (got %)".format(hits));

h[\report].();
0.exit;
)
