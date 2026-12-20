// AudioItem.monitorPlan and its routing in EventList: what an \audioItem event
// makes audible for each monitor: / record: / armed combination.
//   * \input, \item, \both sound the same whatever record: and armed say
//   * true and false keep their older, record-dependent meanings
//   * tempo-follow events obey monitor: too (they once ignored it)
//   * an armed follow event that wants the old take gets it from the follow builders
// Pure language; no server, no audio.
// Run: sclang standalone-tests/audioitem-monitor-test.scd
(
var h = (thisProcess.nowExecutingPath.dirname +/+ "test-helpers.scd").load;
var assert = h[\assert];
var savedArmed = AudioItem.armed;
var plan = { |monitor, record, armed|
	var p;
	AudioItem.armed = armed;
	p = AudioItem.monitorPlan((monitor: monitor, record: record));
	[p[\input], p[\item], p[\record]]
};
var check = { |monitor, record, armed, want|
	var got = plan.(monitor, record, armed);
	assert.(got == want, "monitor: % record: % armed: % -> % (want %)"
		.format(monitor, record, armed, got, want));
};
var list = EventList.anon(\audioItem), split, acts;
var ev = (type: \audioItem, item: "zzz-monitor-test", followTrack: 1, when: 2, dur: 4);
var env = nil;    // no tempoTrack: the list's flat base clock

"== AudioItem monitor tests ==".postln;

[[\input, true, false], [\item, false, true], [\both, true, true]].do { |m|
	[[false, false], [false, true], [true, false], [true, true]].do { |ra|
		check.(m[0], ra[0], ra[1], [m[1], m[2], ra[0] and: { ra[1] }])
	}
};
// monitor:            record armed  input  item   record
check.(false,          false, true,  [false, true,  false]);
check.(nil,            false, false, [false, true,  false]);
check.(false,          true,  false, [false, true,  false]);
check.(false,          true,  true,  [false, false, true]);
check.(true,           false, true,  [true,  true,  false]);
check.(true,           true,  false, [true,  false, false]);
check.(true,           true,  true,  [true,  false, true]);
check.("both",         false, false, [true,  true,  false]);
check.(\bogus,         false, false, [false, true,  false]);

// follow events: \input gives one action, at the event's onset
AudioItem.armed = false;
acts = list.prAudioFollowActions(ev.copy.put(\monitor, \input), env, 0);
assert.(acts.size == 1, "follow + \\input: only the input action (%)".format(acts.size));
assert.((acts[0][0] - list.beatToWall(2, env)).abs < 1e-6, "follow + \\input: starts at when:");
acts = list.prAudioFollowActions(ev.copy.put(\monitor, \input), env, 10);
assert.(acts.isEmpty, "follow + \\input: nothing when playback starts past the event");

// armed recording of a follow event
AudioItem.armed = true;
split = list.prSplitArmedFollow(ev.copy.putAll((record: true, monitor: \both)), env, 0);
assert.(split[0][\monitor] == \input, "armed follow + \\both: the sealed event keeps the input");
split = list.prSplitArmedFollow(ev.copy.putAll((record: true, monitor: \item)), env, 0);
assert.(split[0][\monitor] == false, "armed follow + \\item: the sealed event is silent");
split = list.prSplitArmedFollow(ev.copy.putAll((record: true, monitor: true)), env, 0);
assert.(split[0][\monitor] == true and: { split[1].isEmpty }, "armed follow + true: unchanged");

AudioItem.armed = savedArmed;
h[\report].();
0.exit;
)
