// Headless test: list-level and play-level solo/mute reach inside nested \eventList
// events. A solo naming the nest plays it whole; a mute naming it silences it.
// Pure language — no server needed.
// Run: /Applications/SuperCollider.app/Contents/MacOS/sclang standalone-tests/nest-solo-mute-test.scd
(
var h = (thisProcess.nowExecutingPath.dirname +/+ "test-helpers.scd").load;
var assert = h[\assert];
var mk, count, outer, hits, n;

"== nested solo/mute tests ==".postln;

// outer: leaf \top (1 note), nest \mid (3 notes on its default voice),
// nest \lolo (2 notes: one on voice \x, one default)
// each note is a \func event that records its id
n = { |ev| hits.add(ev[\foo]) };
mk = {
	var o = EventList(\nestSoloTest).clear;
	o.add(0, voice: \top, newType: \func, func: n, foo: 1);
	o.add(0, voice: \mid, newType: \eventList, eventList: EventList.anon.use { |e|
		e.add(0, newType: \func, func: n, foo: 2); e.add(1, newType: \func, func: n, foo: 3);
		e.add(2, newType: \func, func: n, foo: 4);
	});
	o.add(0, voice: \lolo, newType: \eventList, eventList: EventList.anon.use { |e|
		e.add(0, voice: \x, newType: \func, func: n, foo: 5); e.add(1, newType: \func, func: n, foo: 6);
	});
	o
};
count = { |list, solo, mute|
	var ctx = EventList.prNarrowCtx(nil, solo, mute);
	hits = List[];
	list.prepare(100, 0, ctx: ctx).do { |i| i[\send].value };
	hits.asArray.sort
};

outer = mk.();
assert.(count.(outer) == [1, 2, 3, 4, 5, 6], "no solo: everything (got %)".format(count.(outer)));

outer.solo_(\mid);
assert.(count.(outer) == [2, 3, 4], "solo_(\\mid): the whole \\mid nest only (got %)".format(count.(outer)));

outer.solo_(\x);
assert.(count.(outer) == [5], "solo_(\\x): voice inside a nest (got %)".format(count.(outer)));

outer.solo_(nil).mute_(\mid);
assert.(count.(outer) == [1, 5, 6], "mute_(\\mid): nest silenced (got %)".format(count.(outer)));

outer.mute_(\x);
assert.(count.(outer) == [1, 2, 3, 4, 6], "mute_(\\x): voice inside a nest (got %)".format(count.(outer)));

outer.mute_(nil);
assert.(count.(outer, [\mid]) == [2, 3, 4], "play(solo: \\mid): whole nest (got %)".format(count.(outer, [\mid])));
assert.(count.(outer, nil, [\x]) == [1, 2, 3, 4, 6], "play(mute: \\x): inside nest (got %)".format(count.(outer, nil, [\x])));

outer.solo_(\mid);
assert.(count.(outer, nil, [\mid]) == [], "solo_ + play(mute:) on same nest: silent (got %)".format(count.(outer, nil, [\mid])));

// global EventList.solo_/mute_ (session-wide, on top of each list's own)
outer.solo_(nil).mute_(nil);
EventList.solo_(\mid);
assert.(count.(outer) == [2, 3, 4], "global solo_(\\mid): whole nest (got %)".format(count.(outer)));
EventList.solo_(\x);
assert.(count.(outer) == [5], "global solo_(\\x): voice inside nest (got %)".format(count.(outer)));
EventList.solo_(nil).mute_(\mid);
assert.(count.(outer) == [1, 5, 6], "global mute_(\\mid): nest silenced (got %)".format(count.(outer)));
EventList.mute_(\x);
assert.(count.(outer) == [1, 2, 3, 4, 6], "global mute_(\\x): inside nest (got %)".format(count.(outer)));
EventList.mute_(nil).solo_([\mid, \top]);
assert.(count.(outer) == [1, 2, 3, 4], "global solo_([\\mid, \\top]) (got %)".format(count.(outer)));
EventList.solo_(nil);

h[\report].();
0.exit;
)
