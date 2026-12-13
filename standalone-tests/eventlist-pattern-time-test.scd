// EventList.addPattern drains a pattern all at once; time-reading patterns
// (Pstep, Pseg, Penv, Ptime) must still see each event's beat.
// Pure language, no server.
// Run: /Applications/SuperCollider.app/Contents/MacOS/sclang standalone-tests/eventlist-pattern-time-test.scd
(
var ok, near, vals, e, err, before, fails = 0, checks = 0;
near = { |a, b, tol = 1e-6| (a - b).abs < tol };
ok = { |label, cond|
	checks = checks + 1;
	cond.not.if { fails = fails + 1 };
	("%  %".format(cond.if("PASS", "FAIL"), label)).postln
};
vals = { |list, key| list.events.select { |ev| ev[key].notNil }
	.sort { |a, b| a[\when] < b[\when] }.collect { |ev| ev[key] } };

"=== SENTINEL START ===".postln;

e = EventList.new;
e.addPattern(0, Pbind(\x, Pstep([1, 13, 5, 17], 3, inf), \dur, 1), maxEvents: 12);
ok.("Pstep steps every 3 beats", vals.(e, \x) == [1, 1, 1, 13, 13, 13, 5, 5, 5, 17, 17, 17]);

e = EventList.new;
e.addPattern(0, Pbind(\x, Pstep([1, 2], 1.5, inf), \dur, Pseq([0.5, 1], inf)), maxEvents: 5);
ok.("Pstep with uneven dur reads beats, not event counts",
	vals.(e, \x) == [1, 1, 2, 2, 1]);

e = EventList.new;
e.addPattern(4, Pbind(\x, Pstep([1, 2], 2, inf), \dur, 1), maxEvents: 5);
ok.("Pstep counts from the pattern's own start beat", vals.(e, \x) == [1, 1, 2, 2, 1]);

e = EventList.new;
e.addPattern(0, Pbind(\y, Pseg([0, 8], 8, \lin, 1), \dur, 2), 6);
ok.("Pseg ramps with the beat", vals.(e, \y).every { |y, i| near.(y, i * 2) });

e = EventList.new;
e.addPattern(0, Pbind(\x, Pstep([7, 9], 2, inf), \dur, 1), maxEvents: 4);
ok.("maxEvents drain still steps", vals.(e, \x) == [7, 7, 9, 9]);

e = EventList.new;
e.addPattern(0, Pmono(\default, \x, Pstep([3, 4], 2, inf), \dur, 1), maxEvents: 4);
ok.("Pmono drain steps too", vals.(e, \x) == [3, 3, 4, 4]);

before = thisThread.beats;
EventList.new.addPattern(0, Pbind(\x, Pstep([1, 2], 100, inf), \dur, 50), 1000);
ok.("the caller's clock is not moved", near.(thisThread.beats, before, 0.5));

err = try { EventList.new.addPattern(0, Pbind(\x, Prout { Error("boom").throw }), 3); nil }
	{ |x| x.errorString };
ok.("an error in the pattern still reaches the caller", err.notNil and: { err.contains("boom") });

"== % checks, % failures ==".format(checks, fails).postln;
"=== SENTINEL DONE ===".postln;
)
