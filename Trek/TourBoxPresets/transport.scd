// EventList transport

{ |tb, list|
	var el = { list ?? { EventList.current } };
	// systemCmd: unixCmd does not reach blink1-tool from sclang (cause unknown).
	var blink = { |rgb| "blink1-tool --rgb %".format(rgb).systemCmd };

	// Lighter than MyFree: leaves buses, FxBus amps and limiters alone.
	var stopAll = { |l|
		// disarm first: an error in a stop step below must not leave anything armed
		AudioItem.armed = false;
		MIDIItem.armed = false;
		l !? { l.stop };
		AudioItem.stopRecording;   // every open take, and its monitor
		AudioItem.unmonitor;       // monitor-only (unarmed) items
		AudioItem.stopPlaying;     // takes already started (l.stop only cancels pending)
		MIDIItem.stopRecording;
	};

	// EventList.cursor as a beat: Number, section Symbol, or [section, beats].
	var cursorBeat = { |l|
		var c = EventList.cursor;
		case
			{ c.isNumber } { c }
			{ c.isKindOf(Symbol) or: { c.isString } } { l.sectionBeat(c.asSymbol) ? 0 }
			{ c.isArray and: { c.size == 2 } } { (l.sectionBeat(c[0].asSymbol) ? 0) + c[1] }
			{ 0 }
	};

	var setCursor = { |beat, label|
		EventList.cursor = beat;
		("cursor: %%".format(beat, label !? { "  (" ++ label ++ ")" } ? "")).postln;
	};

	var jumpSection = { |l, dir|
		var beat = cursorBeat.(l);
		var starts = l.sectionNames.collect { |n| [l.sectionBeat(n), n] };
		var target = (dir > 0).if
			{ starts.detect { |s| s[0] > (beat + 1e-6) } }
			{ starts.reverse.detect { |s| s[0] < (beat - 1e-6) } };
		target !? { setCursor.(target[0], target[1]) };
	};

	tb.c1 { el.value.play };
	tb.c2 { stopAll.(el.value); blink.("000000") };
	tb.top { AudioItem.armed = true; blink.("FF0000") };
	tb.onChord(\side, \top, { MIDIItem.armed = true; blink.("0000FF") });
	tb.dial { |dir| setCursor.((cursorBeat.(el.value) + dir).max(0)) }.haptic(\weak).step(2);
	tb.onChord(\side, \dial, { |dir| jumpSection.(el.value, dir) }).haptic(\strong);
	tb.dialClick { setCursor.(0) };
	// knob click = ,. in nvim: interpret the block at the cursor (org-aware when
	// the super nvim modules are loaded, else scnvim's stock send_block)
	tb.knobClick {
		Nvim.send("local ok, m = pcall(require, 'super.scnvim_org') "
			"if ok then m.send_block() else require('scnvim.editor').send_block() end")
	};
}
