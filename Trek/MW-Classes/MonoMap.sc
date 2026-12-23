/* TempoMap V2 core (see tempomap-v2-design.md). MonoMaps are strictly
   increasing, invertible maps between named axes. This file defines the map
   types, combinators, transforms, and legacy bridges.

   A MapFrame names an axis by dimension (\beat, \sec, or the \any wildcard).
   Composition checks dimensions only: maps are shapes, and nothing numeric can
   tell which recording an axis refers to, so frames do not try. timeAt/beatAt
   dispatch on dimensions too. A \sec frame may also carry an `origin` note
   (\relative: seconds counted from the map's own first anchor, offset unknown;
   \absolute: take time; a Number: seconds counted from that absolute second —
   an EventList clock stamps its t0 here). It rides along with the frame through
   transforms, inverse and composition, so a list's clock keeps its place in
   recorded time when it is copied, sliced or edited. asAbsolute adds a Number
   origin back in; warpTo and the \mi2 follower read through it.

   Extension: per end, \carry (extend at the boundary slope) or \error.
   No \clamp in the core — a clamped map is not invertible outside its domain.
   Total maps (affine) have domain nil; their extension slots are inert. */

MapFrame {
	var <dimension, <origin;
	*new { |dimension = \any, origin|
		([nil, \relative, \absolute].includes(origin) or: { origin.isNumber }).not.if {
			Error("MapFrame: origin must be nil, \\relative, \\absolute or a Number "
				"(seconds), got %".format(origin)).throw
		};
		^super.newCopyArgs(dimension.asSymbol, origin)
	}
	isRelative { ^origin == \relative }
	// a known offset: seconds on this axis + origin = absolute take time
	isOffset { ^origin.isNumber }
	// the same axis with a Number origin moved by `by` (a rebase of `by` seconds)
	shiftedBy { |by|
		^this.isOffset.if { MapFrame(dimension, origin + by) } { this }
	}
	// composable: same dimension, or either side is the \any wildcard
	unifies { |that|
		^(dimension == \any) or: { that.dimension == \any }
			or: { dimension == that.dimension }
	}
	== { |that|
		^that.isKindOf(MapFrame) and: {
			dimension == that.dimension and: { origin == that.origin }
		}
	}
	hash { ^dimension.hash bitXor: origin.hash }
	printOn { |stream|
		stream << "MapFrame(" << dimension;
		origin !? { stream << ", " << origin };
		stream << ")"
	}
	storeArgs { ^origin.isNil.if { [dimension] } { [dimension, origin] } }
}

MonoMap {
	var <fromFrame, <toFrame, <extendBelow = \carry, <extendAbove = \carry;

	// a bare Symbol is taken as a dimension; nil gives the default dimension
	prAsFrame { |frame, dimension = \any|
		frame.isKindOf(MapFrame).if { ^frame };
		frame.isKindOf(Symbol).if { ^MapFrame(frame) };
		^MapFrame(dimension)
	}
	prSetPolicy { |below, above|
		extendBelow = below ? \carry; extendAbove = above ? \carry;
		[extendBelow, extendAbove].do { |p|
			#[\carry, \error].includes(p).not.if {
				Error("MonoMap: extension must be \\carry or \\error, got %".format(p)).throw
			}
		}
	}

	// subclasses: at(x), invAt(y), inverse, domain ([lo, hi] in input coords, nil = total)
	at { |x| ^this.subclassResponsibility(thisMethod) }
	invAt { |y| ^this.subclassResponsibility(thisMethod) }
	inverse { ^this.subclassResponsibility(thisMethod) }
	domain { ^nil }
	range { var d = this.domain; ^d !? { [this.at(d[0]), this.at(d[1])] } }

	/* f >> g : apply f, then g. Dimension-checked in ComposedMap's constructor.
	   f >>.trim g is (f >> g).trim: everything to its left is trimmed too. */
	>> { |outer, adverb|
		var chain = ComposedMap([this, outer]);
		adverb.isNil.if { ^chain };
		(adverb == \trim).if { ^chain.trim };
		Error("MonoMap >>: unknown adverb %, expected >>.trim".format(adverb)).throw
	}

	/* The span [from, to] of the INPUT axis (beats on a beat -> sec map, seconds
	   on a sec -> sec one) as a finite AnchorMap. Input positions are renumbered
	   so `from` becomes 0; output positions are left alone. An infinite MapSeq is
	   tiled just far enough, so the result is exact, never sampled. A missing
	   bound comes from the finite maps involved: the stretch they all cover,
	   traced back to the input axis. Past a cut end the result carries on at its
	   last piece's slope, so a trimmed groove stops grooving there. */
	trim { |from, to|
		var span = this.prFiniteSpan, lo, hi, policy, finite;
		(span.isNil and: { from.isNil or: { to.isNil } }).if {
			Error("%.trim: nothing finite here to take a length from, pass from and to"
				.format(this.class)).throw
		};
		lo = from ?? { span[0] };
		hi = to ?? { span[1] };
		[lo, hi].do { |v|
			(v.isNumber and: { v.abs < inf }).not.if {
				Error("%.trim: from and to must be finite numbers, got % and %"
					.format(this.class, lo, hi)).throw
			}
		};
		(hi <= lo).if {
			Error("%.trim: need from < to, got % and %".format(this.class, lo, hi)).throw
		};
		/* the finite form below always carries, so an explicit bound past an
		   \error end has to be refused here */
		from !? { this.at(from) };
		to !? { this.at(to) };
		finite = this.prFiniteOver(lo, hi);
		finite.isKindOf(AffineMap).if { finite = finite.asAnchorMap(lo, hi) };
		policy = this.prEndPolicies;
		^AnchorMap(finite.xs, finite.ys, finite.fromFrame, finite.toFrame).trim(lo, hi)
			.prWithPolicies(
				(span.notNil and: { lo <= span[0] }).if { policy[0] } { \carry },
				(span.notNil and: { hi >= span[1] }).if { policy[1] } { \carry })
	}
	/* the older name, kept because the old tempo maps answer it */
	fromBeat { |from, to| ^this.trim(from, to) }

	// input interval covered by every finite map in here; nil when none is finite
	prFiniteSpan { ^this.domain }
	prEndPolicies { ^[extendBelow, extendAbove] }
	/* An AffineMap or an AnchorMap equal to this map on [lo, hi]. Its ends carry:
	   trim checks the bounds and restores the policies. */
	prFiniteOver { |lo, hi| ^this.subclassResponsibility(thisMethod) }
	/* The map as nested Arrays of Symbols and numbers, for files: an archived
	   object is tied to today's instance variables, this is not. nil stands for
	   an unset origin. FunctionMaps have no such form. fromData reads it back. */
	asData {
		Error("%.asData: only maps made of anchors and lines can be written"
			.format(this.class)).throw
	}
	prFrameData { ^[fromFrame, toFrame].collect { |f| [f.dimension, f.origin] } }
	*fromData { |data|
		var kind = data[0], frames, ends;
		(kind == \chain).if { ^ComposedMap(data[1].collect { |d| MonoMap.fromData(d) }) };
		frames = data[3].collect { |f| MapFrame(f[0], f[1]) };
		ends = data[4];
		^switch(kind)
			{ \affine } { AffineMap(data[1], data[2], frames[0], frames[1]) }
			{ \anchors } { AnchorMap(data[1], data[2], frames[0], frames[1], ends[0], ends[1]) }
			{ \seq } {
				MapSeq(data[1].collect { |d| MonoMap.fromData(d) },
					(data[2] == \inf).if { inf } { data[2] },
					frames[0], frames[1], ends[0], ends[1])
			}
			{ Error("MonoMap.fromData: unknown kind %".format(kind)).throw }
	}

	/* built from lines and anchors alone, so every lookup is a bounded search and
	   none can call back into a list: what an EventList clock may be */
	prIsPiecewise { ^false }

	/* Output-side arithmetic: (m + c).at(x) == m.at(x) + c and
	   (m * k).at(x) == m.at(x) * k, k > 0 so the map stays increasing. Input-side
	   shifts are place's job. The generic form chains an AffineMap on the output
	   axis and bakes; AnchorMap and AffineMap fold it into their own data. Only
	   map + number and map * number: a number on the left is not supported. */
	+ { |c|
		^(this >> AffineMap(1, this.prOutputNumber(c, '+'), toFrame, toFrame)).bake
	}
	* { |k|
		^(this >> AffineMap(this.prOutputScale(k), 0, toFrame, toFrame)).bake
	}
	prOutputNumber { |c, op|
		c.isNumber.not.if {
			Error("%: % needs a Number, got %".format(this.class, op, c)).throw
		};
		^c
	}
	prOutputScale { |k|
		(this.prOutputNumber(k, '*') <= 0).if {
			Error("%: * needs k > 0 to stay increasing, got %".format(this.class, k)).throw
		};
		^k
	}

	// Concatenate two finite maps. `other` is treated as a shape and may be a
	// legacy map supported by asMonoMap. Composition uses >> instead.
	// MapSeq lays its cells out from (0, 0), so a Number origin moves by where
	// this map started — the concatenation keeps the first piece's place in time.
	// A side whose axis is the \any wildcard takes the other side's dimension
	// (the rule MapSeq applies to its cells), so one framed piece frames the
	// result; dimensions that disagree are refused by MapSeq.
	++ { |other|
		var frames;
		(other.isKindOf(MonoMap).not and: { other.respondsTo(\asMonoMap) }).if {
			other = other.asMonoMap
		};
		frames = this.prSeqFrames;
		other.isKindOf(MonoMap).if {
			frames = [this.prUnifyFrame(frames[0], other.fromFrame),
				this.prUnifyFrame(frames[1], other.toFrame)]
		};
		^MapSeq([this, other], 1, frames[0], frames[1])
	}
	/* This map repeated as a MapSeq: the map-world twin of an Array's .q
	   (Pseq). `repeats` defaults to 1, as .q does. */
	mq { |repeats = 1|
		var frames = this.prSeqFrames;
		^MapSeq([this], repeats, frames[0], frames[1])
	}
	q { |repeats = 1| ^this.mq(repeats) }
	// MapSeq lays its cells out from (0, 0): a Number origin moves by where this map starts
	prSeqFrames {
		var d = this.domain, r = this.range;
		^[d.notNil.if { fromFrame.shiftedBy(d[0]) } { fromFrame },
			r.notNil.if { toFrame.shiftedBy(r[0]) } { toFrame }]
	}
	prUnifyFrame { |mine, theirs|
		^((mine.dimension == \any) and: { theirs.dimension != \any }).if {
			MapFrame(theirs.dimension, mine.origin)
		} { mine }
	}

	// the frame of the seconds axis on a beat <-> sec map, else nil
	prSecFrame {
		this.mapsDimensions(\beat, \sec).if { ^toFrame };
		this.mapsDimensions(\sec, \beat).if { ^fromFrame };
		^nil
	}
	// the absolute second this map's seconds count from, when it carries one
	secOrigin { ^this.prSecFrame !? { |f| f.isOffset.if { f.origin } } }
	/* Seconds as take time: a Number origin is added back and the axis marked
	   \absolute. Anything else answers the receiver (an \absolute map already is;
	   a \relative one cannot be, and warpTo still refuses it). */
	asAbsolute {
		var o = this.secOrigin, abs = MapFrame(\sec, \absolute);
		o.isNil.if { ^this };
		this.mapsDimensions(\beat, \sec).if {
			^this >> AffineMap(1, o, toFrame, abs)
		};
		^AffineMap(1, o.neg, abs, fromFrame) >> this
	}

	// Rebind the same shape to new axes.
	withFrames { |fromFrame, toFrame| ^this.subclassResponsibility(thisMethod) }

	/* Already a MonoMap. Takes (and ignores) the old maps' asMonoMap arguments so
	   code written against a list's AnchorTempoMap (`e.tempoMap.asMonoMap(origin:
	   \absolute).quantize(…)`) keeps working now that the list holds an AnchorMap.
	   Spelled out rather than `...args` so keyword calls bind. */
	asMonoMap { |fromFrame, toFrame, origin, allowCurved, extendBelow, extendAbove| ^this }

	// Collapse to a single concrete map. AffineMap and AnchorMap are already
	// their own baked form; only ComposedMap has work to do.
	bake { ^this }

	/* Seam tempos for easeTo, as slopes (output per input unit): the tempo
	   leaving this map's end, `before` units in, and entering its start, `after`
	   units in. Generic maps read the anchor piece there; MapSeq answers its
	   cell period. */
	prSeamSlopeOut { |before = 0|
		var b = this.prSeamBaked(\prSeamSlopeOut);
		^b.prSlopeBefore(b.xs.last - before)
	}
	prSeamSlopeIn { |after = 0|
		var b = this.prSeamBaked(\prSeamSlopeIn);
		^b.prSlopeAfter(b.xs.first + after)
	}
	prSeamBaked { |caller|
		var b = this.bake;
		b.isKindOf(AnchorMap).not.if {
			Error("%.%: % stayed symbolic under bake, no anchors to read a seam tempo "
				"from".format(this.class, caller, b.class)).throw
		};
		^b
	}

	/* Absolute placement: at(x) == this.at(x - fromOrigin) + toOrigin.
	   Replaces PlacedTempoMap and scattered `+ t0` arithmetic. The outer frames
	   keep the dimensions but drop any origin note (placing re-origins the axis)
	   unless given. */
	place { |fromOrigin = 0, toOrigin = 0, fromFrame, toFrame|
		var inF = this.prAsFrame(fromFrame, this.fromFrame.dimension);
		var outF = this.prAsFrame(toFrame, this.toFrame.dimension);
		^AffineMap(1, fromOrigin.neg, inF, this.fromFrame)
			>> this
			>> AffineMap(1, toOrigin, this.toFrame, outF)
	}

	// Warp deltas -> deltas: differences of cumulative at/invAt, laid end to end
	// from `from`. Same as deltas.warpTo(map, from). Contract (origin, length
	// preservation, epsilon clamp) lives on mapDeltasFrom in plusArray.sc.
	warp   { |deltas, from = 0| ^deltas.mapDeltasFrom(from, { |p| this.at(p)    }) }
	unwarp { |deltas, from = 0| ^deltas.mapDeltasFrom(from, { |p| this.invAt(p) }) }
	// Pre-rename aliases.
	mapSpans   { |deltas, from = 0| ^this.warp(deltas, from) }
	unmapSpans { |deltas, from = 0| ^this.unwarp(deltas, from) }

	mapsDimensions { |a, b|
		^(fromFrame.dimension == a) and: { toFrame.dimension == b }
	}

	// Frame-dispatched sugar. Valid only when the map connects a beat axis and
	// a seconds axis — a beat->beat map (a groove) answers neither.
	timeAt { |beat|
		this.mapsDimensions(\beat, \sec).if{ ^this.at(beat)};
		this.mapsDimensions(\sec, \beat).if{ ^this.invAt(beat)};
		Error("timeAt: % maps % -> %, not beat<->sec"
			.format(this.class, fromFrame.dimension, toFrame.dimension)).throw
	}
	beatAt { |time|
		this.mapsDimensions(\sec, \beat).if{ ^this.at(time)};
		this.mapsDimensions(\beat, \sec).if{ ^this.invAt(time)};
		Error("beatAt: % maps % -> %, not beat<->sec"
			.format(this.class, fromFrame.dimension, toFrame.dimension)).throw
	}

	/*
	 Mean readers over [from, to], the getters matching setSlope/setTempo/setBpm.
	 A missing bound defaults to that end of the domain; an unbounded map needs
	 both. Bounds past the domain follow the map's extension policy.
	*/
	prMeanBounds { |from, to|
		var d;
		(from.isNil or: { to.isNil }).if {
			d = this.domain;
			d.isNil.if {
				Error("%: unbounded map, pass from: and to:".format(this.class)).throw
			};
			from = from ? d[0];
			to = to ? d[1]
		};
		(from.isNumber and: to.isNumber).not.if {
			Error("%: from and to must be numbers, got % and %"
				.format(this.class, from, to)).throw
		};
		(from >= to).if {
			Error("%: need from < to, got % and %".format(this.class, from, to)).throw
		};
		^[from, to]
	}
	// Mean output units per input unit.
	slope { |from, to|
		#from, to = this.prMeanBounds(from, to);
		^(this.at(to) - this.at(from)) / (to - from)
	}
	// Mean beats per second for a beat -> sec map; nil for near-zero output width.
	// This is the inverse of setTempo over the same span.
	tempo { |from, to|
		var slope;
		this.mapsDimensions(\beat, \sec).not.if {
			Error("%.tempo: needs a beat -> sec map, this one maps % -> %"
				.format(this.class, fromFrame.dimension, toFrame.dimension)).throw
		};
		slope = this.slope(from, to);
		// Avoid unstable reciprocals near zero.
		^(slope > 1e-9).if { slope.reciprocal }
	}
	bpm { |from, to| ^this.tempo(from, to) !? (_ * 60) }
	// Pre-rename aliases.
	spanSlope { |from, to| ^this.slope(from, to) }
	spanTempo { |from, to| ^this.tempo(from, to) }
	spanBpm   { |from, to| ^this.bpm(from, to) }

	prExtensionError { |x, end|
		Error("%: % outside domain % (% end is \\error)"
			.format(this.class, x, this.domain, end)).throw
	}
}

// Total affine map: x * scale + offset, scale > 0. The placement primitive.
AffineMap : MonoMap {
	var <scale, <offset;
	*new { |scale = 1, offset = 0, fromFrame, toFrame|
		^super.new.initAffine(scale, offset, fromFrame, toFrame)
	}
	// framed shorthands, as on AnchorMap: AffineMap.bs(2) is 2 s per beat
	*bs { |scale = 1, offset = 0| ^this.new(scale, offset, \beat, \sec) }
	*sb { |scale = 1, offset = 0| ^this.new(scale, offset, \sec, \beat) }
	*ss { |scale = 1, offset = 0| ^this.new(scale, offset, \sec, \sec) }
	*bb { |scale = 1, offset = 0| ^this.new(scale, offset, \beat, \beat) }
	initAffine { |aScale, anOffset, inF, outF|
		scale = aScale; offset = anOffset;
		(scale <= 0).if {
			Error("AffineMap: scale must be > 0, got %".format(scale)).throw
		};
		fromFrame = this.prAsFrame(inF);
		toFrame = this.prAsFrame(outF);
	}
	at { |x| ^(x * scale) + offset }
	invAt { |y| ^(y - offset) / scale }
	// Constant everywhere, so no bounds are needed (and domain is nil).
	slope { |from, to| ^scale }
	inverse { ^AffineMap(scale.reciprocal, offset.neg / scale, toFrame, fromFrame) }
	withFrames { |fromFrame, toFrame| ^AffineMap(scale, offset, fromFrame, toFrame) }
	/* The same line as two anchors at x = lo and hi. Under \carry on both ends
	   the result agrees with this map everywhere, but it now reports a finite
	   domain [lo, hi]: use it only where anchors are needed (a list clock),
	   never where a total map means something (MapSeq cells, ++). */
	asAnchorMap { |lo = 0, hi = 1|
		(hi <= lo).if {
			Error("AffineMap.asAnchorMap: need lo < hi, got % and %".format(lo, hi)).throw
		};
		^AnchorMap([lo, hi], [this.at(lo), this.at(hi)], fromFrame, toFrame, \carry, \carry)
	}
	asData { ^[\affine, scale, offset, this.prFrameData] }
	prFiniteOver { |lo, hi| ^this }
	prIsPiecewise { ^true }
	// output-side arithmetic folds into the coefficients
	+ { |c| ^AffineMap(scale, offset + this.prOutputNumber(c, '+'), fromFrame, toFrame) }
	* { |k| ^AffineMap(scale * this.prOutputScale(k), offset * k, fromFrame, toFrame) }
	printOn { |stream|
		stream << "AffineMap(" << scale << ", " << offset << ")"
	}
}

// Piecewise-linear map through strictly increasing anchors (xs[i] -> ys[i]).
// The workhorse: fromAnchors is the media-neutral constructor, fromSpans the
// (beats, durs) form. \carry extends at the end-segment slopes.
AnchorMap : MonoMap {
	var <xs, <ys, prInverse;
	*new { |xs, ys, fromFrame, toFrame, extendBelow, extendAbove|
		^super.new.initAnchor(xs, ys, fromFrame, toFrame, extendBelow, extendAbove)
	}
	/* Framed shorthands, named input-then-output axis: bs beat -> sec (a
	   tempo map), sb sec -> beat, ss sec -> sec (a time warp), bb beat ->
	   beat (a groove). AnchorMap.bs([0, 2, 4], [0, 1.6, 2]). */
	*bs { |xs, ys, extendBelow, extendAbove| ^this.new(xs, ys, \beat, \sec, extendBelow, extendAbove) }
	*sb { |xs, ys, extendBelow, extendAbove| ^this.new(xs, ys, \sec, \beat, extendBelow, extendAbove) }
	*ss { |xs, ys, extendBelow, extendAbove| ^this.new(xs, ys, \sec, \sec, extendBelow, extendAbove) }
	*bb { |xs, ys, extendBelow, extendAbove| ^this.new(xs, ys, \beat, \beat, extendBelow, extendAbove) }
	/* A map built from its RATE at breakpoints: how fast the input axis runs
	   against the output (1 / slope). The frames give the rate its meaning:
	   beat -> sec (the default) makes it a tempo in SC's sense, beats per
	   second (1 = 60 bpm, 0.5 = half speed); sec -> sec a time warp's speed
	   factor; beat -> beat a groove's stretch. `xs` are breakpoint positions
	   on the input axis (strictly increasing), `rates` the rate at each,
	   `q` the shape of each segment (a number, or an array cycled over the
	   xs.size - 1 segments), the ritard family:
	     1  rate linear in the input      2  rate linear in the output
	     0  exponential                  -1  1 / rate linear in the input
	   Equal neighbouring rates make a hold (q is moot).
	     AnchorMap.ramp([0, 8, 16, 32], [1, 1, 0.5, 0.5], 1)
	   is 8 beats at tempo 1, a ramp to 0.5 over 8 beats, 16 beats at 0.5.
	   As a clock: `groove >> AnchorMap.ramp(...)`. As a time warp on an
	   existing clock, xs counting that clock's seconds:
	     clock >> AnchorMap.ramp([0, 8, 16], [1, 1, 0.5], 1, \sec, \sec)
	   The output starts at 0 at xs.first. Breakpoint outputs are integrated
	   to within Simpson's rule per piece; a ramp is `oversample` linear
	   pieces, and a ramp at either end is pinned so \carry continues at
	   exactly the end rate. */
	*ramp { |xs, rates, q = 1, fromFrame, toFrame, oversample = 32,
		extendBelow, extendAbove|
		var x, y = 0, outXs, outYs, qs, n, map;
		xs = xs.asArray; rates = rates.asArray;
		((xs.size < 2) or: { rates.size != xs.size }).if {
			Error("AnchorMap.ramp: need as many rates as xs (at least 2), got % and %"
				.format(xs.size, rates.size)).throw
		};
		xs.any { |v| v.isNumber.not }.if {
			Error("AnchorMap.ramp: xs must be numbers, got %".format(xs)).throw
		};
		xs.doAdjacentPairs { |a, b|
			(b <= a).if {
				Error("AnchorMap.ramp: xs must be strictly increasing (% then %)"
					.format(a, b)).throw
			}
		};
		rates.any { |r| r.isNumber.not or: { r <= 0 } }.if {
			Error("AnchorMap.ramp: rates must be > 0, got %".format(rates)).throw
		};
		qs = q.asArray;
		qs.any { |v| v.isNumber.not }.if {
			Error("AnchorMap.ramp: q must be a number or numbers, got %".format(q)).throw
		};
		((oversample.isNumber.not) or: { oversample < 1 }).if {
			Error("AnchorMap.ramp: oversample must be >= 1, got %".format(oversample)).throw
		};
		n = oversample.asInteger;
		x = xs.first; outXs = [x]; outYs = [0];
		(xs.size - 1).do { |i|
			var d = xs[i + 1] - xs[i], r0 = rates[i], r1 = rates[i + 1];
			var w = r1 / r0, qi = qs.wrapAt(i);
			((w - 1).abs < 1e-12).if {
				y = y + (d / r0);
				outXs = outXs.add(xs[i + 1]); outYs = outYs.add(y)
			} {
				// slope at u is 1 / (r0 * v(u)); Simpson per piece
				var slope = { |u| (r0 * this.prRitardV(u, w, qi)).reciprocal };
				n.do { |k|
					var ua = k / n, ub = (k + 1) / n;
					y = y + ((d / n) / 6 * (slope.(ua) + (4 * slope.((ua + ub) * 0.5))
						+ slope.(ub)));
					outXs = outXs.add((k == (n - 1)).if { xs[i + 1] } { xs[i] + (d * ub) });
					outYs = outYs.add(y)
				}
			}
		};
		map = this.new(outXs, outYs, fromFrame ? \beat, toFrame ? \sec,
			extendBelow ? \carry, extendAbove ? \carry);
		// pin a ramp at either end to its exact end rate so \carry continues it
		((rates[rates.size - 2] - rates.last).abs > 1e-12).if {
			map = map.prPinExit(xs.last, rates.last.reciprocal)
		};
		((rates[1] - rates.first).abs > 1e-12).if {
			map = map.prPinEntry(xs.first, rates.first.reciprocal)
		};
		^map
	}
	/* An Array of beat -> beat maps, one per player: an ensemble that drifts
	   and keeps listening to itself. Nominal tempo is 1, so the tempo comes
	   from whatever follows:
	     AnchorMap.ensemble(5, 300).collect(_ >> AffineMap.bs(0.6))
	   Each beat a player hears how far their onset is from the mean of all
	   players (the gap) and corrects for it in two ways: position at once
	   (correction), and tempo (speedBackUp, slowBackDown). Against that, tempo
	   drifts, as a sum of layers that forget at different rates (memory).
	   Every quantity is in beats or a ratio, so jitter scales with the tempo
	   composed after it. Beat 0 is jittered too and may fall just before 0. */
	*ensemble { |players = 5, beats = 300,
		playerDrift = 0.006,     // long-run spread of each player's own tempo (0.006 = 0.6%)
		groupDrift = 0.001,      // the same, shared by the whole band
		jitter = 0.01,           // sd of each onset in beats; does not accumulate
		correction = 0.25,       // alpha: fraction of the gap closed at once, tempo unchanged
		speedBackUp = 0.08,      // beta when behind the group: tempo change per beat of gap
		slowBackDown = 0.035,    // beta when ahead of it; about 1:1.7, from Thomson et al.
		memory = #[2, 10, 50, 250]|    // beats each drift layer takes to forget, >= 1
		var pulls, weights, step, shared, layers, clocks, periods, onsets;
		[[\players, players, 1], [\beats, beats, 1]].do { |spec|
			var name, value, least;
			#name, value, least = spec;
			(value.isNumber.not or: { value.asInteger != value } or: { value < least }).if {
				Error("AnchorMap.ensemble: % must be a positive integer, got %"
					.format(name, value)).throw
			}
		};
		memory = memory.asArray;
		(memory.isEmpty or: { memory.any { |m| m.isNumber.not or: { m < 1 } } }).if {
			Error("AnchorMap.ensemble: memory must be numbers >= 1 (beats), got %"
				.format(memory)).throw
		};
		players = players.asInteger; beats = beats.asInteger;
		pulls = memory.reciprocal;
		// every layer gets equal long-run strength, and together they have sd 1
		weights = pulls.collect { |p| (1 - (1 - p).squared).sqrt } / pulls.size.sqrt;
		step = { |row, amount|
			row * (1 - pulls) + weights.collect { |w| 0.0.gauss(w * amount) }
		};
		shared = 0 ! pulls.size;
		layers = { 0 ! pulls.size } ! players;
		clocks = 0 ! players;
		periods = 1 ! players;
		// beats + 1 onsets, so the map covers `beats` whole beats
		onsets = (beats + 1).collect {
			var now = clocks + ({ 0.0.gauss(jitter) } ! players);
			var gaps = now - now.mean;    // positive = behind the group
			var stretch;
			shared = step.(shared, groupDrift);
			layers = layers.collect { |row| step.(row, playerDrift) };
			stretch = layers.collect { |row| (row.sum + shared.sum).exp };
			periods = periods - gaps.collect { |gap|
				gap * (gap > 0).if { speedBackUp } { slowBackDown }
			};
			clocks = clocks + (periods * stretch) - (gaps * correction);
			now
		}.flop;    // one onset list per player
		onsets.do { |ys|
			ys.doAdjacentPairs { |a, b|
				(b <= a).if {
					Error("AnchorMap.ensemble: a player's onsets ran backwards (% then %); "
						"lower jitter (%), the drifts or the corrections"
						.format(a, b, jitter)).throw
				}
			}
		};
		^onsets.collect { |ys| this.bb((0 .. beats), ys) }
	}
	// args spelled out, not `... rest`: sclang cannot bind keyword args to a
	// rest parameter and silently drops them (frames would default to \any)
	*fromAnchors { |xs, ys, fromFrame, toFrame, extendBelow, extendAbove|
		^this.new(xs, ys, fromFrame, toFrame, extendBelow, extendAbove)
	}
	// paired span arrays starting at (x0, y0) — cumulative sums of the spans
	*fromSpans { |spansIn, spansOut, x0 = 0, y0 = 0, fromFrame, toFrame, extendBelow, extendAbove|
		^this.new(
			([x0] ++ spansIn).integrate,
			([y0] ++ spansOut).integrate,
			fromFrame, toFrame, extendBelow, extendAbove)
	}
	// Return q-family durations. initialDur is first; w is exit/entry tempo, so
	// the final duration approaches initialDur/w. Uses ritard's quadrature.
	*ritardDurs { |initialDur = 1, numDurs = 8, w = 0.5, q = 2, oversample = 32|
		((numDurs.isNumber.not)
			or: { numDurs.asInteger != numDurs }
			or: { numDurs < 1 }).if {
				Error("AnchorMap.ritardDurs: numDurs must be a positive integer, got %"
					.format(numDurs)).throw
		};
		((initialDur.isNumber.not) or: { initialDur <= 0 }).if {
			Error("AnchorMap.ritardDurs: initialDur must be > 0, got %"
				.format(initialDur)).throw
		};
		((w.isNumber.not) or: { w <= 0 }).if {
			Error("AnchorMap.ritardDurs: w must be > 0 — it is a tempo RATIO "
				"(end / start), not a bpm; got %".format(w)).throw
		};
		q.isNumber.not.if {
			Error("AnchorMap.ritardDurs: q must be a number, got %".format(q)).throw
		};
		((oversample.isNumber.not)
			or: { oversample.asInteger != oversample }
			or: { oversample < 1 }).if {
				Error("AnchorMap.ritardDurs: oversample must be a positive integer, got %"
					.format(oversample)).throw
		};
		^(0 .. (numDurs - 1)).collect { |i|
			var acc = 0.0;
			var prev = this.prRitardV(i / numDurs, w, q).reciprocal;
			oversample.do { |j|
				var cur = this.prRitardV(
					(i + ((j + 1) / oversample)) / numDurs, w, q).reciprocal;
				acc = acc + ((prev + cur) * 0.5 / oversample);
				prev = cur
			};
			acc * initialDur
		}
	}
	initAnchor { |anXs, anYs, inF, outF, below, above|
		/*
		 collect() is the defensive COPY as much as the coercion: without it the map
		 shares storage with the caller's arrays, so a later `xs[i] = ...` would edit
		 the anchors behind the strictly-increasing check and the prInverse cache.
		*/
		xs = anXs.asArray.collect(_.asFloat);
		ys = anYs.asArray.collect(_.asFloat);
		(xs.size != ys.size or: { xs.size < 2 }).if {
			Error("AnchorMap: need equal-size anchor arrays of at least 2 points (got % and %)"
				.format(anXs.size, anYs.size)).throw
		};
		[xs, ys].do { |a|
			a.doAdjacentPairs { |p, q|
				(q <= p).if {
					Error("AnchorMap: anchors must be strictly increasing (% then %)"
						.format(p, q)).throw
				}
			}
		};
		fromFrame = this.prAsFrame(inF);
		toFrame = this.prAsFrame(outF);
		this.prSetPolicy(below, above);
	}
	domain { ^[xs.first, xs.last] }
	at { |x|
		var i;
		(x < xs.first).if {
			(extendBelow == \error).if { this.prExtensionError(x, \below) };
			^ys.first + ((x - xs.first) * this.prSlope(0))
		};
		(x > xs.last).if {
			(extendAbove == \error).if { this.prExtensionError(x, \above) };
			^ys.last + ((x - xs.last) * this.prSlope(xs.size - 2))
		};
		i = this.prSegment(xs, x);
		^ys[i] + ((x - xs[i]) * this.prSlope(i))
	}
	invAt { |y| ^this.inverse.at(y) }
	// exact and cheap: swap the anchor arrays (extension ends keep their sides —
	// the map is increasing, so below stays below)
	inverse {
		^prInverse ?? {
			prInverse = AnchorMap(ys, xs, toFrame, fromFrame, extendBelow, extendAbove)
		}
	}
	// output-side arithmetic folds into the anchors; extension policy kept
	+ { |c|
		^AnchorMap(xs, ys + this.prOutputNumber(c, '+'), fromFrame, toFrame,
			extendBelow, extendAbove)
	}
	* { |k|
		^AnchorMap(xs, ys * this.prOutputScale(k), fromFrame, toFrame,
			extendBelow, extendAbove)
	}
	withFrames { |fromFrame, toFrame|
		^AnchorMap(xs, ys, fromFrame, toFrame, extendBelow, extendAbove)
	}
	// ---- Non-mutating transforms. Frames and extension policies are preserved.
	// Bake MapSeq or ComposedMap before applying them.

	/* Keep only group-boundary anchors. `groups` is a positive integer or a
	   cyclic array of sizes, counted in ANCHOR SPANS. `every` (input units,
	   a number or a cyclic array) counts on the input axis instead: the map
	   is read at a grid stepped from its first x, so after an oversampling
	   edit (easeTo, ritard, curve) `clump(every: 4)` still keeps one point
	   per 4-beat bar, straight between bars and exactly on the map at each.
	   `every` wins over `groups`. Endpoints and total extents are preserved. */
	clump { |groups = 2, every|
		var sizes = groups.asArray, nSpans = xs.size - 1, keep = [0], pos = 0, gi = 0;
		every.notNil.if { ^this.prClumpEvery(every) };
		(sizes.isEmpty or: {
			sizes.any { |n| n.isNumber.not or: { n.asInteger != n } or: { n <= 0 } }
		}).if {
			Error("AnchorMap.clump: group sizes must be positive integers, got %"
				.format(groups)).throw
		};
		while { pos < nSpans } {
			pos = min(pos + sizes.wrapAt(gi), nSpans);
			keep = keep.add(pos);
			gi = gi + 1;
		};
		^AnchorMap(keep.collect { |i| xs[i] }, keep.collect { |i| ys[i] },
			fromFrame, toFrame, extendBelow, extendAbove)
	}
	prClumpEvery { |every|
		var steps = every.asArray, x1 = xs.last, grid = [xs.first], pos = xs.first, gi = 0;
		(steps.isEmpty or: { steps.any { |n| n.isNumber.not or: { n <= 0 } } }).if {
			Error("AnchorMap.clump: every must be positive input units, got %"
				.format(every)).throw
		};
		while { pos = pos + steps.wrapAt(gi); pos < x1 } {
			grid = grid.add(pos);
			gi = gi + 1;
		};
		// a grid point a hair short of the end would leave a sliver span
		((x1 - grid.last) < (1e-9 * max(1.0, x1.abs))).if { grid.pop };
		grid = grid.add(x1);
		^AnchorMap(grid, grid.collect { |x| this.prAnchorY(x) },
			fromFrame, toFrame, extendBelow, extendAbove)
	}

	// Sample a monotone cubic Hermite curve with `oversample` segments per span.
	// Fritsch-Carlson tangent clamping preserves monotonicity. Original anchors
	// stay exact; `amount` blends linear (0) to curved (1). `cyclic` gives both
	// ends one shared slope, for a cell that repeats: cell.curve(cyclic: true).mq(inf)
	// has no tempo jump at the loop point (amount < 1 leaves part of it).
	curve { |amount = 1, oversample = 32, cyclic = false|
		var n = xs.size, m, bs, ts;
		(oversample.isNumber.not
			or: { oversample.asInteger != oversample }
			or: { oversample < 1 }).if {
				Error("AnchorMap.curve: oversample must be a positive integer, got %"
					.format(oversample)).throw
		};
		(amount == 0).if {
			^AnchorMap(xs, ys, fromFrame, toFrame, extendBelow, extendAbove)
		};
		m = this.prMonotoneTangents(xs, ys, cyclic);
		bs = Array(((n - 1) * oversample) + 1);
		ts = Array(((n - 1) * oversample) + 1);
		(n - 1).do { |k|
			var h = xs[k + 1] - xs[k], dy = ys[k + 1] - ys[k];
			oversample.do { |j|
				var u = j / oversample;
				var lin = ys[k] + (dy * u);
				var herm = this.prHermite(u, ys[k], ys[k + 1], m[k] * h, m[k + 1] * h);
				bs = bs.add(xs[k] + (h * u));
				ts = ts.add(lin + ((herm - lin) * amount));
			};
			// u == 0 is algebraically exact already; assign anyway so no rounding
			// can ever move an original anchor off its recorded position
			bs[k * oversample] = xs[k];
			ts[k * oversample] = ys[k];
		};
		bs = bs.add(xs.last); ts = ts.add(ys.last);
		^AnchorMap(bs, ts, fromFrame, toFrame, extendBelow, extendAbove)
	}

	// Blend output anchors toward the line through the endpoints. amount 0 is
	// unchanged; 1 gives constant slope. For amount in [0, 1], monotonicity and
	// total output extent are preserved. Optional bounds limit the edit; bounds
	// equal to the full domain give the same exact result as an unbounded call.
	quantize { |amount = 1, from, to|
		(from.isNil and: { to.isNil }).if { ^this.prQuantizeAll(amount) };
		^this.transformSpan(
			from ? xs.first,
			to ? xs.last, 
			{ |cell|
				cell.prQuantizeAll(amount) 
			}
		)
	}
	prQuantizeAll { |amount = 1|
		var x0 = xs.first, y0 = ys.first;
		var slope = (ys.last - y0) / (xs.last - x0);
		var newYs = xs.collect { |x, i|
			(ys[i] * (1 - amount)) + ((y0 + ((x - x0) * slope)) * amount)
		};
		// pin both ends bit-exact (the blend is already equal to within rounding)
		newYs[0] = ys.first;
		newYs[newYs.size - 1] = ys.last;
		^AnchorMap(xs, newYs, fromFrame, toFrame, extendBelow, extendAbove)
	}

	// Apply a Friberg–Sundberg tempo curve. `w` is exit/entry tempo and `q`
	// positions the change. w is required unless quantize is 1, where nil fits
	// it from the map's end slopes. Endpoints stay fixed. `flatten` (alias
	// `quantize`, the older name) selects the base: 0 preserves recorded rubato;
	// 1 first makes it constant-slope. flatten wins when both are given.
	ritard { |w, q = 2, amount = 1, oversample = 32, quantize = 0, flatten|
		var x0 = xs.first, x1 = xs.last, y0 = ys.first, y1 = ys.last;
		var span = x1 - x0, height = y1 - y0, nSpans = xs.size - 1;
		var ratio, allXs, vs, cum, k, origYs, baseYs, base, newYs;
		quantize = flatten ? quantize;
		this.prPeriodLike.not.if {
			Error("AnchorMap.ritard: needs a beat -> sec map or a ratio map (sec -> sec, "
				"beat -> beat), this one maps % -> %"
				.format(fromFrame.dimension, toFrame.dimension)).throw
		};
		q.isNumber.not.if {
			Error("AnchorMap.ritard: q must be a number, got %".format(q)).throw
		};
		(oversample.isNumber.not
			or: { oversample.asInteger != oversample }
			or: { oversample < 1 }).if {
				Error("AnchorMap.ritard: oversample must be a positive integer, got %"
					.format(oversample)).throw
		};
		((amount < 0) or: { amount > 1 }).if {
			"AnchorMap.ritard: amount % is outside [0, 1] — monotonicity is only "
				"guaranteed inside it".format(amount).warn
		};
		// Preserve the original anchors for the identity case.
		(amount == 0).if {
			^AnchorMap(xs, ys, fromFrame, toFrame, extendBelow, extendAbove)
		};
		((quantize.isNumber.not) or: { quantize < 0 } or: { quantize > 1 }).if {
			Error("AnchorMap.ritard: quantize must be a number in [0, 1], got %"
				.format(quantize)).throw
		};
		// A fitted w reads the trend off this map's own end slopes. Multiplying that
		// back onto an unflattened base would apply the trend twice, so it is refused
		// rather than silently doubled.
		(w.isNil and: { quantize < 1 }).if {
			Error("AnchorMap.ritard: w must be given when quantize < 1 — fitting it from "
				"this map's ends and then multiplying it back on would double the trend "
				"already in the performance").throw
		};
		ratio = w ?? { this.prFitTempoRatio };
		((ratio.isNumber.not) or: { ratio <= 0 }).if {
			Error("AnchorMap.ritard: w must be > 0 — it is a tempo RATIO (end / start), "
				"not a bpm; got %".format(w)).throw
		};
		allXs = (0 .. (nSpans * oversample)).collect { |i|
			x0 + (span * i / (nSpans * oversample))
		};
		(xs.size > 2).if { allXs = allXs ++ xs.copyRange(1, xs.size - 2) };
		allXs = allXs.sort;
		// Merge original anchors with the sampling grid without duplicates.
		allXs = allXs.select { |x, i|
			(i == 0) or: { (x - allXs[i - 1]) > (1e-12 * max(1.0, x.abs)) }
		};
		allXs[0] = x0; allXs[allXs.size - 1] = x1;
		vs = allXs.collect { |x| this.prRitardV((x - x0) / span, ratio, q) };
		origYs = allXs.collect { |x| this.prAnchorY(x) };
		// The integrand is weighted by the BASE's performed durations, so the curve
		// multiplies that base instead of replacing it. quantize 1 makes the base
		// constant-slope, which is exactly the old "integrate over input width" path.
		base = (quantize > 0).if { this.prQuantizeAll(quantize) };
		baseYs = base.isNil.if { origYs } { allXs.collect { |x| base.prAnchorY(x) } };
		// Integrate reciprocal tempo by trapezoid; normalization pins both ends.
		cum = Array(allXs.size).add(0.0);
		(allXs.size - 1).do { |i|
			cum = cum.add(cum[i] + ((baseYs[i + 1] - baseYs[i]) * 0.5
				* (vs[i].reciprocal + vs[i + 1].reciprocal)))
		};
		k = height / cum.last;
		newYs = cum.collect { |c, i|
			(origYs[i] * (1 - amount)) + ((y0 + (c * k)) * amount)
		};
		// Pin both ends bit-exactly.
		newYs[0] = y0;
		newYs[newYs.size - 1] = y1;
		^AnchorMap(allXs, newYs, fromFrame, toFrame, extendBelow, extendAbove)
	}

	// Blend with a map of the same dimensions, using the union of both anchor sets.
	// amount 0 is this map; 1 is `other`; the default 0.5 is halfway, as in Object.blend.
	blend { |other, amount = 0.5|
		var us, ys2;
		(fromFrame.unifies(other.fromFrame) and: { toFrame.unifies(other.toFrame) }).not.if {
			Error("AnchorMap.blend: dimension mismatch — % / % vs % / %"
				.format(fromFrame, toFrame, other.fromFrame, other.toFrame)).throw
		};
		((amount < 0) or: { amount > 1 }).if {
			"AnchorMap.blend: amount % is outside [0, 1] — monotonicity is only "
				"guaranteed inside it".format(amount).warn
		};
		us = (xs ++ (other.tryPerform(\xs) ? []).asArray).sort;
		// drop duplicates: two maps sharing an anchor would give AnchorMap a repeat
		us = us.select { |x, i| (i == 0) or: { (x - us[i - 1]) > (1e-12 * max(1.0, x.abs)) } };
		ys2 = us.collect { |x| this.at(x).blend(other.at(x), amount) };
		^AnchorMap(us, ys2, fromFrame, toFrame, extendBelow, extendAbove)
	}

	// Smooth each span toward the overlap-weighted mean slope of a centered
	// input-axis window, defaulting to one quarter of the input extent. Endpoints
	// and total output extent stay fixed. O(n^2).
	quantizeWindow { |amount = 1, window|
		var w = window ?? { (xs.last - xs.first) / 4 };
		var nSpans = xs.size - 1, inW, outW, newW, newYs;
		(w.isNumber.not or: { w <= 0 }).if {
			Error("AnchorMap.quantizeWindow: window must be > 0 input units, got %"
				.format(window)).throw
		};
		// bit-exact identity: the width round trip below is not exact at amount 0
		(amount == 0).if {
			^AnchorMap(xs, ys, fromFrame, toFrame, extendBelow, extendAbove)
		};
		inW = xs.differentiate.drop(1);
		outW = ys.differentiate.drop(1);
		newW = nSpans.collect { |i|
			var lo = ((xs[i] + xs[i + 1]) * 0.5) - (w * 0.5);
			var hi = lo + w;
			var num = 0, den = 0, local;
			nSpans.do { |j|
				var o = min(hi, xs[j + 1]) - max(lo, xs[j]);
				(o > 0).if { num = num + (o * outW[j] / inW[j]); den = den + o };
			};
			// den > 0 always: span i itself overlaps its own centred window
			local = (den > 0).if { num / den } { outW[i] / inW[i] };
			(outW[i] * (1 - amount)) + (local * inW[i] * amount)
		};
		newW = newW * ((ys.last - ys.first) / newW.sum);
		newYs = ([ys.first] ++ newW).integrate;
		newYs[nSpans] = ys.last;
		^AnchorMap(xs, newYs, fromFrame, toFrame, extendBelow, extendAbove)
	}

	// The high-pass twin of quantizeWindow: remove DRIFT (tempo movement slower than
	// `window` input units, default a quarter of the extent) and keep the JITTER
	// riding on it. quantizeWindow's local mean slope is the drift estimate; each
	// span is rescaled by flat-slope / drift-slope, so its ratio to the local trend
	// is what survives. Endpoints and total output extent stay fixed. amount blends
	// from unchanged (0) to fully de-drifted (1). Limits: a window wider than the
	// domain leaves the map unchanged (all of it counts as constant tempo), and one
	// narrower than a span flattens it completely (nothing is slower than the window
	// but nothing is jitter either), i.e. quantize(1). O(n^2).
	detrend { |amount = 1, window|
		var slow, inW, o, s, g, newW, newYs;
		(amount == 0).if {
			^AnchorMap(xs, ys, fromFrame, toFrame, extendBelow, extendAbove)
		};
		slow = this.quantizeWindow(1, window);
		inW = xs.differentiate.drop(1);
		o = ys.differentiate.drop(1);
		s = slow.ys.differentiate.drop(1);
		g = inW * ((ys.last - ys.first) / (xs.last - xs.first));
		newW = o.collect { |ow, i| (ow * (1 - amount)) + ((ow * g[i] / s[i]) * amount) };
		newW = newW * ((ys.last - ys.first) / newW.sum);
		newYs = ([ys.first] ++ newW).integrate;
		newYs[newYs.size - 1] = ys.last;
		^AnchorMap(xs, newYs, fromFrame, toFrame, extendBelow, extendAbove)
	}

	// Materialize high-end \carry extrapolation as an anchor without changing the
	// map's values. Low-end growth would move the origin and is deliberately absent;
	// \error policy refuses extension.
	extendTo { |to|
		to.isNumber.not.if {
			Error("AnchorMap.extendTo: `to` must be a number, got %".format(to)).throw
		};
		(to <= xs.last).if { ^this };
		(extendAbove == \error).if {
			Error("AnchorMap.extendTo: cannot reach % — this map's high end is \\error, "
				"so it has no extrapolation to materialize (domain %)"
				.format(to, this.domain)).throw
		};
		^AnchorMap(
			xs ++ [to],
			ys ++ [ys.last + ((to - xs.last) * this.prSlope(xs.size - 2))],
			fromFrame, toFrame, extendBelow, extendAbove)
	}

	// ---- Local, non-mutating edits. Cut into cells, edit one, then reassemble.

	// Cut at strictly increasing interior boundaries; none returns the whole map
	// as one cell. Cells retain absolute coordinates. New cut anchors are exact
	// PL points. Outer policies are preserved; internal ends use \carry.
	slices { |boundaries|
		var raw = boundaries.asArray, cuts, edges, n;
		raw.any { |x| x.isNumber.not }.if {
			Error("AnchorMap.slices: boundaries must be numbers, got %"
				.format(boundaries)).throw
		};
		cuts = raw.collect(_.asFloat);
		cuts.doAdjacentPairs { |a, b|
			(b <= a).if {
				Error("AnchorMap.slices: boundaries must be strictly increasing (% then %)"
					.format(a, b)).throw
			}
		};
		cuts.do { |x|
			((x <= xs.first) or: { x >= xs.last }).if {
				Error("AnchorMap.slices: boundary % is not strictly inside the domain %"
					.format(x, this.domain)).throw
			}
		};
		edges = [xs.first] ++ cuts ++ [xs.last];
		n = edges.size - 1;
		^n.collect { |k|
			var lo = edges[k], hi = edges[k + 1], cellXs, cellYs;
			cellXs = [lo]; cellYs = [this.prAnchorY(lo)];
			xs.do { |x, i|
				((x > lo) and: { x < hi }).if {
					cellXs = cellXs.add(x); cellYs = cellYs.add(ys[i])
				}
			};
			cellXs = cellXs.add(hi); cellYs = cellYs.add(this.prAnchorY(hi));
			AnchorMap(cellXs, cellYs, fromFrame, toFrame,
				(k == 0).if { extendBelow } { \carry },
				(k == (n - 1)).if { extendAbove } { \carry })
		}
	}

	/* MonoMap.trim on a map that is already anchors. trim(8) answers a map whose
	   beat 0 is this map's beat 8, the contract of MIDIItemTempoMap.fromBeat, so
	   `trim(8).quantize(1, 0, 6)` addresses the trimmed map's beats. Seconds are
	   NOT re-zeroed: the first anchor's output keeps the absolute placement that
	   the old map kept in t0. from/to default to the ends and may lie outside the
	   domain (read through the extension policy, like the old map's timeAt).
	   slices is the form that keeps the original beat numbers. */
	trim { |from, to|
		var lo = from ? xs.first, hi = to ? xs.last, cellXs, cellYs;
		(hi <= lo).if {
			Error("AnchorMap.trim: need from < to, got % and %".format(lo, hi)).throw
		};
		cellXs = [lo]; cellYs = [this.prAnchorY(lo)];
		xs.do { |x, i|
			((x > lo) and: { x < hi }).if { cellXs = cellXs.add(x); cellYs = cellYs.add(ys[i]) }
		};
		cellXs = cellXs.add(hi); cellYs = cellYs.add(this.prAnchorY(hi));
		^AnchorMap(cellXs - lo, cellYs, this.prRenumberedFrame(lo), toFrame,
			(lo <= xs.first).if { extendBelow } { \carry },
			(hi >= xs.last).if { extendAbove } { \carry })
	}
	/* fromFrame once input position lo is renumbered 0: a Number origin moves by
	   lo, and an \absolute axis becomes one counted from lo */
	prRenumberedFrame { |lo|
		((lo != 0) and: { fromFrame.origin == \absolute }).if {
			^MapFrame(fromFrame.dimension, lo)
		};
		^fromFrame.shiftedBy(lo)
	}
	prWithPolicies { |below, above|
		((below == extendBelow) and: { above == extendAbove }).if { ^this };
		^AnchorMap(xs, ys, fromFrame, toFrame, below, above)
	}
	asData { ^[\anchors, xs, ys, this.prFrameData, [extendBelow, extendAbove]] }
	prFiniteOver { |lo, hi| ^this.prWithPolicies(\carry, \carry) }
	prIsPiecewise { ^true }

	/* Legacy MIDIItemTempoMap readers, beat -> sec maps only. times and beats are
	   measured from the first anchor, as the old map's were (its t0 held the
	   offset; here ys.first does). beatDomain and timeDomain are the real domain
	   and range: the old map's always started at 0, and generic readers
	   (prSrcTimeAt, prSrcOffset, addItem's source origin) subtract
	   timeDomain.first, so a map whose anchors start elsewhere still reads right. */
	times { this.prNeedBeatSec(\times); ^ys - ys.first }
	beats { this.prNeedBeatSec(\beats); ^xs.differentiate.drop(1) }
	beatDomain { this.prNeedBeatSec(\beatDomain); ^this.domain }
	timeDomain { this.prNeedBeatSec(\timeDomain); ^this.range }
	/* Slope reads as a period: beat -> sec (sec per beat), or a ratio map
	   whose axes share a dimension (sec -> sec time warp, beat -> beat
	   groove), where it is a dimensionless stretch. The tempo-curve edits
	   (ritard, ritardSpan) work on any of these; sec -> beat would invert w. */
	prPeriodLike {
		^this.mapsDimensions(\beat, \sec) or: {
			(fromFrame.dimension == toFrame.dimension) and: { fromFrame.dimension != \any }
		}
	}
	prNeedBeatSec { |caller|
		this.mapsDimensions(\beat, \sec).not.if {
			Error("AnchorMap.%: needs a beat -> sec map, this one maps % -> %"
				.format(caller, fromFrame.dimension, toFrame.dimension)).throw
		}
	}

	// Replace one span with func.(cell). The result must bake to an AnchorMap and
	// keep the input width. Output-width changes shift later material.
	transformSpan { |from, to, func|
		var cells, mid, edited;
		# cells, mid = this.prSpanCells(from, to, \transformSpan);
		edited = func.value(cells[mid]);
		edited.isKindOf(MonoMap).not.if {
			Error("AnchorMap.transformSpan: func must answer a MonoMap, got %"
				.format(edited.class)).throw
		};
		edited = edited.bake;
		edited.isKindOf(AnchorMap).not.if {
			Error("AnchorMap.transformSpan: func's map does not bake to an AnchorMap (got %)"
				.format(edited.class)).throw
		};
		this.prCheckSpanWidth(cells[mid], edited, \transformSpan);
		^this.prFromCells(cells.copy.put(mid, edited), \transformSpan)
	}


	// Re-anchor one span from input-unit IOIs (`durs`) and performed output-axis
	// positions (`onsets`). `to` defaults to from + durs.sum and only validates
	// the span. amount 0 is unchanged; 1 fully aligns events. Total width stays
	// fixed up to the first-onset tolerance below, so later material can move by
	// that same bounded offset.
	quantizeToRhythm { |durs, onsets, from, to, amount = 1|
		var sum, edited;
		durs.isString.if { durs = durs.beats };
		durs = durs.asArray;
		(from.isNumber.not).if {
			Error("AnchorMap.quantizeToRhythm: from must be an input-axis number, "
				"got %".format(from)).throw
		};
		(durs.isEmpty or: { durs.every { |d| d.isNumber and: { d > 0 } }.not }).if {
			Error("AnchorMap.quantizeToRhythm: durs must be a non-empty array of "
				"positive input-unit IOIs, got %".format(durs)).throw
		};
		sum = durs.sum;
		to = to ?? { from + sum };
		(to.isNumber.not).if {
			Error("AnchorMap.quantizeToRhythm: to must be an input-axis number, "
				"got %".format(to)).throw
		};
		(((to - from) - sum).abs > 1e-9).if {
			Error("AnchorMap.quantizeToRhythm: the durs span % but [%, %] is % — "
				"`to` is a check, not a rescale, so fix the count or leave `to` out"
				.format(sum, from, to, to - from)).throw
		};
		onsets.isNil.if {
			Error("AnchorMap.quantizeToRhythm: onsets is required — % durs, no "
				"onsets. This method never picks; query them first, e.g. "
				"p.onsets(%, %)".format(durs.size, from, to)).throw
		};
		onsets = onsets.asArray;
		onsets.every(_.isNumber).not.if {
			Error("AnchorMap.quantizeToRhythm: onsets must be performed positions "
				"on the output axis, got %".format(onsets)).throw
		};
		(onsets.size != durs.size).if {
			Error("AnchorMap.quantizeToRhythm: % onsets for % durs — one onset per "
				"rhythmic event. Got: %".format(onsets.size, durs.size, onsets)).throw
		};
		onsets.differentiate.drop(1).every(_ > 0).not.if {
			Error("AnchorMap.quantizeToRhythm: onsets must be strictly increasing, "
				"got %".format(onsets)).throw
		};
		// Edit one cell; transformSpan preserves everything outside it.
		edited = this.transformSpan(from, to, { |cell|
			// Reject a first onset more than half a performed duration from the start.
			var lo = cell.at(from), hi = cell.at(to);
			var tol = 0.5 * (cell.at(from + durs[0]) - lo);
			((onsets.first - lo).abs > tol).if {
				Error("AnchorMap.quantizeToRhythm: % sits at % in the current map, "
					"but the first onset is at % — off by %, more than half the "
					"first dur's performed width (%). Wrong span, or a "
					"missing/extra leading onset?"
					.format(from, lo, onsets.first, onsets.first - lo, tol)).throw
			};
			(onsets.last >= (hi - 1e-9)).if {
				Error("AnchorMap.quantizeToRhythm: the last onset (%) is at or past "
					"the span's end (% = %) — every onset must lie inside the span's "
					"performed window.".format(onsets.last, to, hi)).throw
			};
			// Close the final output span at the map's end; retain absolute coordinates.
			AnchorMap.fromSpans(durs, (onsets ++ [hi]).differentiate.drop(1),
				x0: from, y0: onsets.first,
				fromFrame: cell.fromFrame, toFrame: cell.toFrame)
		});
		^(amount == 1).if { edited } { this.blend(edited, amount) }
	}

	// Scale a span's output width while preserving its internal proportions.
	// preserveTotal compensates by uniformly scaling material outside the span.
	// This private factor scales duration (> 1 is slower); public scaleTempo
	// scales tempo.
	prStretchSpan { |from, to, factor, preserveTotal = false|
		var cells, mid, spanW, total, k;
		((factor.isNumber.not) or: { factor <= 0 }).if {
			Error("AnchorMap.scaleTempo: k must be > 0, got %".format(factor.reciprocal)).throw
		};
		# cells, mid = this.prSpanCells(from, to, \scaleTempo);
		spanW = cells[mid].ys.last - cells[mid].ys.first;
		cells = cells.copy.put(mid, cells[mid].prScaledY(factor));
		preserveTotal.if {
			(cells.size < 2).if {
				Error("AnchorMap.scaleTempo: preserveTotal needs material outside the "
					"span, but [%, %] covers the whole domain %"
					.format(from, to, this.domain)).throw
			};
			total = ys.last - ys.first;
			k = (total - (spanW * factor)) / (total - spanW);
			(k <= 0).if {
				Error("AnchorMap.scaleTempo: k % leaves no room — the stretched span (%) "
					"is not shorter than the whole output extent (%)"
					.format(factor.reciprocal, spanW * factor, total)).throw
			};
			cells = cells.collect { |c, i| (i == mid).if { c } { c.prScaledY(k) } };
		};
		^this.prFromCells(cells, \scaleTempo)
	}

	// Set a span's mean slope while preserving its internal proportions.
	setSlope { |slope, from, to|
		var outW;
		((slope.isNumber.not) or: { slope <= 0 }).if {
			Error("AnchorMap.setSlope: slope must be > 0, got %".format(slope)).throw
		};
		from = from ? xs.first; to = to ? xs.last;
		this.prCheckSpan(from, to, \setSlope);
		outW = this.prAnchorY(to) - this.prAnchorY(from);
		^this.prStretchSpan(from, to, slope * (to - from) / outW)
	}

	// Set mean beats per second on a beat -> sec map. Optional bounds default to
	// the whole map; internal rubato is preserved by uniform scaling.
	// m.setTempo(x, a, b).tempo(a, b) == x.
	setTempo { |tempo, from, to|
		this.mapsDimensions(\beat, \sec).not.if {
			Error("AnchorMap.setTempo: needs a beat -> sec map, this one maps % -> %"
				.format(fromFrame.dimension, toFrame.dimension)).throw
		};
		((tempo.isNumber.not) or: { tempo <= 0 }).if {
			Error("AnchorMap.setTempo: tempo must be > 0, got %".format(tempo)).throw
		};
		^this.setSlope(tempo.reciprocal, from, to)
	}
	// Same operation in bpm. setBpm is the ABSOLUTE form ("land on this value"),
	// scaleTempo the relative one ("multiply by k").
	setBpm { |bpm, from, to|
		((bpm.isNumber.not) or: { bpm <= 0 }).if {
			Error("AnchorMap.setBpm: bpm must be > 0, got %".format(bpm)).throw
		};
		^this.setTempo(bpm / 60, from, to)
	}

	// Apply ritard to a span. pinEntry preserves incoming tempo by stretching the
	// span and shifting later material; otherwise width stays fixed. High-end
	// \carry is extended automatically. toBpm requires pinEntry and replaces w.
	// `quantize` is ritard's, forwarded: 0 multiplies the performance in the span,
	// 1 flattens it first (what this did before the change). `oversample` is
	// ritard's too: linear pieces per span of the cell.
	ritardSpan { |from, to, w, q = 2, amount = 1, pinEntry = false, toBpm, quantize = 0,
		oversample = 32, flatten|
		var shaped;
		var grown = this.extendTo(to);
		quantize = flatten ? quantize;
		(grown !== this).if {
			^grown.ritardSpan(from, to, w, q, amount, pinEntry, toBpm, quantize, oversample)
		};
		this.prCheckSpan(from, to, \ritardSpan);
		toBpm.notNil.if {
			w.notNil.if {
				Error("AnchorMap.ritardSpan: give w OR toBpm, not both (got % and %)"
					.format(w, toBpm)).throw
			};
			((toBpm.isNumber.not) or: { toBpm <= 0 }).if {
				Error("AnchorMap.ritardSpan: toBpm must be > 0, got %".format(toBpm)).throw
			};
			this.mapsDimensions(\beat, \sec).not.if {
				Error("AnchorMap.ritardSpan: toBpm needs a beat -> sec map; on a ratio map "
					"(% -> %) give w".format(fromFrame.dimension, toFrame.dimension)).throw
			};
			(pinEntry != true).if {
				Error("AnchorMap.ritardSpan: toBpm needs pinEntry: true — without it the "
					"span is rescaled to keep its width and the exit tempo is not the "
					"target").throw
			};
			(from <= xs.first).if {
				Error("AnchorMap.ritardSpan: toBpm is resolved against the tempo arriving "
					"at %, and the span starts at the domain edge — there is none"
					.format(from)).throw
			};
			// With pinEntry, w times the incoming tempo is the requested exit tempo.
			w = (toBpm / 60) * this.prSlopeBefore(from)
		};
		shaped = this.transformSpan(from, to, { |cell|
			cell.ritard(w, q, amount, oversample, quantize) });
		pinEntry.not.if { ^shaped };
		// amount 0 is identity for the entire edit, including pinEntry.
		(amount == 0).if { ^shaped };
		(from <= xs.first).if {
			"AnchorMap.ritardSpan: pinEntry needs material before the span to take its "
				"entry tempo from, but [%, %] starts at the domain edge"
				.format(from, to).warn;
			^shaped
		};
		/* Slope is sec/beat, so this ratio matches the shaped entry to the incoming
		   tempo. On a flattened base (quantize 1) the entry is the curve's own
		   starting slope, projected back from its first two pieces: a piece's slope
		   is the curve's mean over that piece, and pinning that mean left a steep
		   curve (q >= 2) entering slow and missing its exit tempo by several
		   percent. With rubato in the base the pieces are not one smooth curve, so
		   the first piece is matched as before. */
		shaped = shaped.prStretchSpan(from, to, this.prSlopeBefore(from) / (quantize >= 1).if {
			shaped.prEntrySlope(from) } { shaped.prSlopeAfter(from) });
		/* The last piece is the curve's mean over that piece, short of the exit
		   tempo. With the entry pinned and the full curve applied to a flat base,
		   the exit is known exactly (entry tempo times w): end on a short piece at
		   that slope so \carry, or the material after the span, continues from the
		   true exit tempo. */
		((quantize >= 1) and: { amount == 1 } and: { w.notNil }).if {
			shaped = shaped.prPinExit(to, this.prSlopeBefore(from) / w)
		};
		^shaped
	}

	/* Concatenate maps and smooth their tempo seam over `before` and `after`.
	   `other` must be a beat -> sec map. `w` (exit / entry tempo) defaults to the
	   ratio of the seam tempos.
	   `flatten` 1 (default) straightens the window and fits w from the pieces
	   just outside it (a MapSeq's cell period on that side).
	   Below 1 the window MORPHS: each side splits into a mean tempo and a
	   pattern (its pieces relative to that mean). Each piece eases from its
	   period on this side to its period on other's along the q curve, so a
	   groove grows in (or turns into the other groove) instead of switching at
	   the join; the pieces are renormalized so the mean still follows the
	   curve exactly and the window lasts what that mean promises. A MapSeq
	   side extends its cycle across the whole window; a baked side has a
	   pattern only on its own side of the join. Means are a MapSeq's cell
	   period, else the mean over the window's part on that side.
	   `flatten` scales the pattern depth mid-window, tapering to full depth at
	   both edges (a raised cosine), so neither edge steps. */
	easeTo { |other, before = 1, after = 0, q = 2, amount = 1, w, oversample = 32,
		flatten = 1|
		^this.prEaseTo(other, before, after, q, amount, w, oversample, flatten, nil)
	}
	// seqA: the MapSeq this map was baked from (MapSeq.easeTo), else nil
	prEaseTo { |other, before, after, q, amount, w, oversample, flatten, seqA|
		var joined, join, lo, hi, dx, dy, seqB, mA, mB, rA, rB, bps, pA, pB;
		(other.isKindOf(MonoMap).not and: { other.respondsTo(\asMonoMap) }).if {
			other = other.asMonoMap
		};
		((flatten.isNumber.not) or: { flatten < 0 } or: { flatten > 1 }).if {
			Error("AnchorMap.easeTo: flatten must be in [0, 1], got %".format(flatten)).throw
		};
		// read before baking: the cell period is gone once the MapSeq is anchors
		other.isKindOf(MapSeq).if { seqB = other };
		(other.isKindOf(AnchorMap).not and: { other.isKindOf(MonoMap) }).if {
			other = other.bake
		};
		other.isKindOf(AnchorMap).not.if {
			Error("AnchorMap.easeTo: needs a map that bakes to anchors, got %"
				.format(other.class)).throw
		};
		this.mapsDimensions(\beat, \sec).not.if {
			Error("AnchorMap.easeTo: needs a beat -> sec map, this one maps % -> %"
				.format(fromFrame.dimension, toFrame.dimension)).throw
		};
		other.mapsDimensions(\beat, \sec).not.if {
			Error("AnchorMap.easeTo: `other` must be a beat -> sec map, that one maps "
				"% -> %".format(other.fromFrame.dimension, other.toFrame.dimension)).throw
		};
		((before.isNumber.not) or: { after.isNumber.not }
			or: { before < 0 } or: { after < 0 }).if {
				Error("AnchorMap.easeTo: before and after must be >= 0, got % and %"
					.format(before, after)).throw
		};
		((before + after) <= 0).if {
			Error("AnchorMap.easeTo: the ease window has no width — give before "
				"and/or after").throw
		};
		(before >= (xs.last - xs.first)).if {
			Error("AnchorMap.easeTo: before % does not fit in this map's % beats, and "
				"the window needs material ahead of it to take its entry tempo from"
				.format(before, xs.last - xs.first)).throw
		};
		(after > (other.xs.last - other.xs.first)).if {
			Error("AnchorMap.easeTo: after % does not fit in other's % beats"
				.format(after, other.xs.last - other.xs.first)).throw
		};
		// Preserve this map's low policy and other's high policy.
		joined = MapSeq([this, other], 1, fromFrame, toFrame,
			extendBelow, other.extendAbove).bake;
		joined.isKindOf(AnchorMap).not.if {
			Error("AnchorMap.easeTo: the concatenation did not bake to anchors").throw
		};
		// bake translates to (0, 0); restore this map's origin.
		dx = xs.first - joined.xs.first;
		dy = ys.first - joined.ys.first;
		((dx != 0) or: { dy != 0 }).if {
			joined = AnchorMap(joined.xs + dx, joined.ys + dy,
				fromFrame, toFrame, extendBelow, other.extendAbove)
		};
		join = xs.last;
		lo = join - before;
		hi = join + after;
		/* Flattening the whole window removes the seam step with the rubato;
		   this path (and its exact entry/exit pins) is unchanged. */
		(flatten >= 1).if {
			w = w ?? {
				(seqA !? { seqA.prSeamSlopeOut } ?? { joined.prSlopeBefore(lo) })
				/ (seqB !? { seqB.prSeamSlopeIn } ?? { joined.prSlopeAfter(hi) })
			};
			^joined.ritardSpan(lo, hi, w, q, amount, true, quantize: 1, oversample: oversample)
		};
		// side means: cell period, else the window's part on that side, else the edge piece
		mA = seqA !? { seqA.prSeamSlopeOut } ?? {
			(before > 0).if { (joined.at(join) - joined.at(lo)) / before }
				{ joined.prSlopeBefore(lo) } };
		mB = seqB !? { seqB.prSeamSlopeIn } ?? {
			(after > 0).if { (joined.at(hi) - joined.at(join)) / after }
				{ joined.prSlopeAfter(hi) } };
		w = w ?? { mA / mB };
		(amount == 0).if { ^joined };
		pA = this.prEasePattern(seqA, joined, xs.first, join, mA, lo, hi, true);
		pB = this.prEasePattern(seqB, joined, join, join, mB, lo, hi, false);
		rA = pA[0]; rB = pB[0]; bps = pA[1] ++ pB[1];
		^joined.transformSpan(lo, hi, { |cell|
			cell.prMorphCell(w, q, amount, flatten, oversample, mA, rA, rB, bps) })
	}

	/* [ratio function, breakpoints] for one side's pattern: piece slope / mean.
	   A MapSeq repeats its cycle from `origin` across the window (the cycle
	   phase is kept); a baked side has its pieces on its own side of the join
	   (before it for this side, after it for other) and no pattern (1) beyond. */
	prEasePattern { |seq, joined, origin, join, mean, lo, hi, isBefore|
		var cyc, period, c0, bps = [], k, kEnd;
		seq.isNil.if {
			^[{ |x|
				((x < join) == isBefore).if { joined.prSlopeAt(x) / mean } { 1 }
			}, joined.xs.select { |x| (x > lo) and: { x < hi } }]
		};
		cyc = MapSeq(seq.cells, 1, seq.fromFrame, seq.toFrame).bake;
		c0 = cyc.xs.first;
		period = cyc.xs.last - c0;
		k = ((lo - origin) / period).floor;
		kEnd = ((hi - origin) / period).ceil;
		while { k <= kEnd } {
			bps = bps ++ (cyc.xs - c0 + origin + (k * period));
			k = k + 1
		};
		^[{ |x| cyc.prSlopeAt(((x - origin) % period) + c0) / mean },
			bps.select { |x| (x > lo) and: { x < hi } }]
	}

	/* One window of easeTo's morph (flatten < 1). Every phase point eases
	   its OWN period along the q curve, so the groove's extrema bow the way q
	   says (convex below 1, straight at 1, concave above) even when the mean
	   tempo does not move:
	     raw(x, u) = pa / V(u, pa / pb)
	     pa = mA * (1 + d * (rA(x) - 1)),  pb = mB * (1 + d * (rB(x) - 1))
	   with mB = mA / w and d = 1 - flatten * (1 - cos 2pi u) / 2. Averaging
	   curves of different ratios is not itself a q curve, so the result is
	   renormalized: slope = raw * F(u), F = M / N / E, where M = mA / v(u, w)
	   is the mean the ease promises, N the beat-weighted mean of raw over the
	   window's actual phase pairs, and E = (M/N at u=0)^(1-u) * (M/N at
	   u=1)^u takes out what partial cycles leave, so F is exactly 1 at both
	   edges. Entry is this side's own slope, exit other's; transformSpan
	   ripples later material. Pieces split at every pattern breakpoint;
	   within a piece the ratios are read at the midpoint and the rest by
	   trapezoid. amount blends from the unedited window; at 1 the window ends
	   on a short piece at the exact exit slope. */
	prMorphCell { |w, q, amount, flatten, oversample, mA, rA, rB, bps|
		var x0 = xs.first, x1 = xs.last, y0 = ys.first, span = x1 - x0;
		var n = (xs.size - 1) * oversample, mB = mA / w;
		var allXs, us, fs, segs, segW, cum, origYs, newYs, out, raw, meanRaw, e0, e1;
		var pieces, bumpK;
		raw = { |ra, rb, u|
			var d = 1 - (flatten * (1 - cos(2pi * u)) * 0.5);
			var pa = mA * (1 + (d * (ra - 1))), pb = mB * (1 + (d * (rb - 1)));
			pa / this.prRitardV(u, pa / pb, q)
		};
		allXs = (0 .. n).collect { |i| x0 + (span * i / n) };
		allXs = (allXs ++ xs ++ bps).select { |x| (x >= x0) and: { x <= x1 } }.sort;
		allXs = allXs.select { |x, i|
			(i == 0) or: { (x - allXs[i - 1]) > (1e-12 * max(1.0, x.abs)) }
		};
		allXs[0] = x0; allXs[allXs.size - 1] = x1;
		us = allXs.collect { |x| (x - x0) / span };
		// the window's phase pairs: [width, rA, rB] between pattern breakpoints
		segs = [x0] ++ bps.select { |x| (x > x0) and: { x < x1 } }.sort ++ [x1];
		segs = (segs.size - 1).collect { |i|
			var a = segs[i], b = segs[i + 1];
			[b - a, rA.((a + b) * 0.5), rB.((a + b) * 0.5)]
		}.select { |s| s[0] > 0 };
		segW = segs.sum { |s| s[0] };
		meanRaw = { |u| segs.sum { |s| s[0] * raw.(s[1], s[2], u) } / segW };
		fs = us.collect { |u| mA / this.prRitardV(u, w, q) / meanRaw.(u) };
		e0 = fs.first; e1 = fs.last;
		fs = fs.collect { |f, i| f / ((e0 ** (1 - us[i])) * (e1 ** us[i])) };
		/* Each beat sees one phase at its own u, not the window's average at
		   that u, which leaves a small second-order drift in the total. A bump
		   (1 + k sin pi u), zero at both edges, takes it out: k is solved so the
		   window lasts exactly the integral of M / E. */
		pieces = (allXs.size - 1).collect { |i|
			var xa = allXs[i], xb = allXs[i + 1], xm = (xa + xb) * 0.5;
			var ra = rA.(xm), rb = rB.(xm), h = (xb - xa) * 0.5;
			var ga = fs[i] * raw.(ra, rb, us[i]), gb = fs[i + 1] * raw.(ra, rb, us[i + 1]);
			[h * (ga + gb), h * ((ga * sin(pi * us[i])) + (gb * sin(pi * us[i + 1]))),
				h * ((fs[i] * meanRaw.(us[i])) + (fs[i + 1] * meanRaw.(us[i + 1])))]
		};
		bumpK = pieces.sum { |p| p[1] };
		bumpK = (bumpK > 0).if { (pieces.sum { |p| p[2] } - pieces.sum { |p| p[0] }) / bumpK } { 0 };
		cum = Array(allXs.size).add(0.0);
		pieces.do { |p, i| cum = cum.add(cum[i] + p[0] + (bumpK * p[1])) };
		origYs = allXs.collect { |x| this.prAnchorY(x) };
		newYs = cum.collect { |c, i| (origYs[i] * (1 - amount)) + ((y0 + c) * amount) };
		newYs[0] = y0;
		out = AnchorMap(allXs, newYs, fromFrame, toFrame, extendBelow, extendAbove);
		(amount == 1).if {
			out = out.prPinExit(x1, mA * rB.(x1 - (1e-9 * max(1.0, x1.abs))) / w)
		};
		^out
	}

	// Multiply the beat numbering by `k`, leaving performed times alone: tempo scales
	// by k and timeAt(k * b) == the old timeAt(b). The beat-axis twin of scaleTempo,
	// matching MIDIItemTempoMap.scaleBeats so an EventList clock takes the same call.
	scaleBeats { |k = 1|
		this.prNeedBeatSec(\scaleBeats);
		((k.isNumber.not) or: { k <= 0 }).if {
			Error("AnchorMap.scaleBeats: k must be > 0, got %".format(k)).throw
		};
		^AnchorMap(xs * k, ys, fromFrame, toFrame, extendBelow, extendAbove)
	}

	// Multiply tempo by `k`, preserving beat positions and rubato. Optional bounds
	// ripple later material unless preserveTotal rescales the material outside.
	// Use setBpm/setTempo for an absolute target.
	scaleTempo { |k = 1, from, to, preserveTotal = false|
		((k.isNumber.not) or: { k <= 0 }).if {
			Error("AnchorMap.scaleTempo: k must be > 0, got %".format(k)).throw
		};
		(from.isNil and: { to.isNil } and: { preserveTotal.not }).if {
			^this.prScaledY(k.reciprocal)
		};
		^this.prStretchSpan(from ? xs.first, to ? xs.last, k.reciprocal, preserveTotal)
	}

	// value at a cut: bit-exact when the cut IS an anchor, the PL lerp otherwise
	prAnchorY { |x|
		var i = xs.indexOf(x);
		^i.notNil.if { ys[i] } { this.at(x) }
	}
	// pure output-axis scale about this map's own start. factor 1 answers the
	// receiver rather than round-tripping through y0 + (y - y0), which is not
	// bit-exact.
	prScaledY { |factor|
		var y0 = ys.first;
		(factor == 1).if { ^this };
		^AnchorMap(xs, ys.collect { |y| y0 + ((y - y0) * factor) },
			fromFrame, toFrame, extendBelow, extendAbove)
	}
	prCheckSpan { |from, to, caller|
		((from.isNumber.not) or: { to.isNumber.not }).if {
			Error("AnchorMap.%: from and to must be numbers, got % and %"
				.format(caller, from, to)).throw
		};
		(from >= to).if {
			Error("AnchorMap.%: need from < to, got % and %".format(caller, from, to)).throw
		};
		((from < xs.first) or: { to > xs.last }).if {
			Error("AnchorMap.%: span [%, %] is not inside the domain %"
				.format(caller, from, to, this.domain)).throw
		};
		^this
	}
	// [cells, index of the span's cell]. A span end that coincides with a domain
	// end is NOT cut: slices refuses a boundary there (it would make a
	// zero-width cell), and there is nothing to keep on that side anyway.
	prSpanCells { |from, to, caller|
		var cuts = [];
		this.prCheckSpan(from, to, caller);
		(from > xs.first).if { cuts = cuts.add(from) };
		(to < xs.last).if { cuts = cuts.add(to) };
		^[this.slices(cuts), (from > xs.first).if { 1 } { 0 }]
	}
	prCheckSpanWidth { |cell, edited, caller|
		var want = cell.xs.last - cell.xs.first;
		var got = edited.xs.last - edited.xs.first;
		((got - want).abs > 1e-9).if {
			Error("AnchorMap.%: the transform changed the span's INPUT width (% -> %); "
				"input positions are labels and must survive".format(caller, want, got)).throw
		};
		^edited
	}
	// Reassemble and validate cells, restoring the receiver's absolute origin.
	prFromCells { |someCells, caller|
		var baked = MapSeq(someCells, 1, fromFrame, toFrame, extendBelow, extendAbove).bake;
		baked.isKindOf(AnchorMap).not.if {
			Error("AnchorMap.%: the edited cells do not flatten to anchors (got %)"
				.format(caller, baked.class)).throw
		};
		^AnchorMap(baked.xs + xs.first, baked.ys + ys.first,
			fromFrame, toFrame, extendBelow, extendAbove)
	}

	// cubic Hermite basis on one span, local u in [0, 1]
	prHermite { |u, y0, y1, m0, m1|
		var u2 = u * u, u3 = u2 * u;
		^( ((2 * u3) - (3 * u2) + 1) * y0 )
		+ ( (u3 - (2 * u2) + u) * m0 )
		+ ( (((-2) * u3) + (3 * u2)) * y1 )
		+ ( (u3 - u2) * m1 )
	}
	// per-node tangents dy/dx with the Fritsch-Carlson monotonicity clamp:
	// keeps the interpolant increasing, so tempo can never go negative
	prMonotoneTangents { |x, y, cyclic = false|
		var dx = x.differentiate.drop(1).collect { |i| max(i.abs, 1e-9) };
		var d = y.differentiate.drop(1) / dx;   // secant slopes, size n-1
		var n = x.size;
		var m = [d[0]];
		(n - 2).do { |i| m = m.add((d[i] + d[i + 1]) * 0.5) };
		m = m.add(d.last);
		// the end meets the start: average the slopes across the seam
		cyclic.if { m[0] = (d[0] + d.last) * 0.5; m[n - 1] = m[0] };
		(n - 1).do { |k|
			(d[k] == 0).if
				{ m[k] = 0; m[k + 1] = 0 }
				{
					var a = m[k] / d[k];
					var bb = m[k + 1] / d[k];
					var s = (a * a) + (bb * bb);
					(s > 9).if {
						var tau = 3 / s.sqrt;
						m[k] = tau * a * d[k];
						m[k + 1] = tau * bb * d[k];
					}
				}
		};
		// The clamp may have lowered one end only. Lowering a tangent never breaks
		// monotonicity, so both ends take the smaller.
		cyclic.if { m[0] = min(m[0], m[n - 1]); m[n - 1] = m[0] };
		^m
	}

	// Normalized Friberg–Sundberg tempo: v(0)=1, v(1)=w. q controls the timing of
	// change; q=0 uses the geometric limit w**u. Class-side for ritardDurs reuse.
	*prRitardV { |u, w, q|
		(q.abs < 1e-9).if { ^w ** u };
		^(max(1 + (((w ** q) - 1) * u), 1e-12)) ** (q.reciprocal)
	}
	prRitardV { |u, w, q| ^this.class.prRitardV(u, w, q) }
	// Fit exit/entry tempo from the cell; a single span implies ratio 1.
	prFitTempoRatio {
		var nSpans = xs.size - 1;
		(nSpans < 2).if {
			"AnchorMap.ritard: cannot fit w from a single-span cell — using 1 "
				"(constant tempo)".warn;
			^1.0
		};
		^this.prSlope(0) / this.prSlope(nSpans - 1)
	}
	// Find adjacent slopes by tolerant anchor position; outside uses the carry slope.
	prSlopeBefore { |x|
		var i = xs.detectIndex { |v| v >= (x - 1e-9) };
		^this.prSlope(max((i ? (xs.size - 1)) - 1, 0))
	}
	prSlopeAfter { |x|
		var i = xs.detectIndex { |v| v > (x + 1e-9) };
		^this.prSlope(min(max((i ? (xs.size - 1)) - 1, 0), xs.size - 2))
	}
	prSlope { |i| ^(ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i]) }
	// slope of the piece containing x (right-continuous; edge pieces beyond the domain)
	prSlopeAt { |x| ^this.prSlope(this.prSegment(xs, x)) }
	/* End the piece arriving at anchor x on a short final piece of the given
	   slope (sec/beat), keeping x's time: an anchor goes in just before x. The
	   piece is 1/100 of the arriving piece, at most 1e-3 beats. Answers the
	   receiver when x is not an anchor or the piece would not stay increasing. */
	prPinExit { |x, slope|
		var i = xs.detectIndex { |v| (v - x).abs <= (1e-9 * max(1.0, x.abs)) };
		var d, yIn, newXs, newYs;
		(i.isNil or: { i < 1 } or: { slope.isNumber.not } or: { slope <= 0 }).if { ^this };
		d = min(1e-3, (xs[i] - xs[i - 1]) * 0.01);
		yIn = ys[i] - (d * slope);
		(yIn <= ys[i - 1]).if { ^this };
		newXs = xs.copy.insert(i, xs[i] - d);
		newYs = ys.copy.insert(i, yIn);
		^AnchorMap(newXs, newYs, fromFrame, toFrame, extendBelow, extendAbove)
	}
	// prPinExit's mirror: a short piece just after anchor x at `slope`.
	prPinEntry { |x, slope|
		var i = xs.detectIndex { |v| (v - x).abs <= (1e-9 * max(1.0, x.abs)) };
		var d, yOut, newXs, newYs;
		(i.isNil or: { i >= (xs.size - 1) } or: { slope.isNumber.not } or: { slope <= 0 }).if {
			^this
		};
		d = min(1e-3, (xs[i + 1] - xs[i]) * 0.01);
		yOut = ys[i] + (d * slope);
		(yOut >= ys[i + 1]).if { ^this };
		newXs = xs.copy.insert(i + 1, xs[i] + d);
		newYs = ys.copy.insert(i + 1, yOut);
		^AnchorMap(newXs, newYs, fromFrame, toFrame, extendBelow, extendAbove)
	}
	/* Slope at x looking right, read from the curve rather than one piece: the
	   first two pieces' mean slopes sit at their midpoints, and a straight line
	   through them is extended back to x: second-order on a sampled smooth
	   curve, meaningless across rubato. Falls back to the piece slope when there
	   is no second piece, and never answers a non-positive slope. */
	prEntrySlope { |x|
		var i = xs.detectIndex { |v| v > (x + 1e-9) };
		var s1, s2, m1, m2, s0;
		(i.isNil or: { i < 1 } or: { (i + 1) >= xs.size }).if { ^this.prSlopeAfter(x) };
		s1 = this.prSlope(i - 1);
		s2 = this.prSlope(i);
		m1 = (xs[i - 1] + xs[i]) * 0.5;
		m2 = (xs[i] + xs[i + 1]) * 0.5;
		s0 = s1 + ((s1 - s2) * (m1 - x) / (m2 - m1));
		^(s0 > 0).if { s0 } { s1 }
	}
	// binary search: greatest i with a[i] <= x, in 0..size-2
	prSegment { |a, x|
		var lo = 0, hi = a.size - 2, mid;
		while { lo < hi } {
			mid = (lo + hi + 1) div: 2;
			(a[mid] <= x).if { lo = mid } { hi = mid - 1 };
		};
		^lo
	}
	printOn { |stream|
		stream << "AnchorMap(" << xs.size << " anchors, [" << xs.first << ".." << xs.last << "])"
	}
}

// Lazy left-to-right composition. Frames are checked at construction; call
// checkComposable for an early domain check.
ComposedMap : MonoMap {
	var <maps;
	*new { |maps|
		^super.new.initComposed(maps)
	}
	initComposed { |someMaps|
		// flatten nested compositions so chains stay one level deep
		maps = someMaps.collect { |m|
			m.isKindOf(ComposedMap).if { m.maps } { [m] }
		}.flatten(1);
		(maps.size < 1).if { Error("ComposedMap: empty chain").throw };
		maps.doAdjacentPairs { |f, g|
			f.toFrame.unifies(g.fromFrame).not.if {
				Error("ComposedMap: dimension mismatch — % feeds % but % expects %"
					.format(f, f.toFrame, g, g.fromFrame)).throw
			}
		};
		fromFrame = maps.first.fromFrame;
		toFrame = maps.last.toFrame;
	}
	at { |x| var v = x; maps.do { |m| v = m.at(v) }; ^v }
	invAt { |y| var v = y; maps.reverseDo { |m| v = m.invAt(v) }; ^v }
	inverse { ^ComposedMap(maps.reverse.collect(_.inverse)) }
	domain { ^maps.first.domain }
	/* Walk the chain, narrowing [lo, hi] wherever a link's domain is tighter than
	   what reaches it. A bound is only pulled back from inside that image, so no
	   \error end upstream can refuse it. */
	prFiniteSpan {
		var lo, hi;
		maps.do { |m, i|
			var d = m.prFiniteSpan, a, b;
			d.notNil.if {
				lo.notNil.if { a = this.prThrough(lo, i); b = this.prThrough(hi, i) };
				(a.notNil and: { (b <= d[0]) or: { a >= d[1] } }).if {
					Error("ComposedMap.trim: % is never reached, its input covers % but the "
						"links before it only give %".format(m, d, [a, b])).throw
				};
				(a.isNil or: { a < d[0] }).if { lo = this.prPullback(d[0], i) };
				(b.isNil or: { b > d[1] }).if { hi = this.prPullback(d[1], i) }
			}
		};
		^lo !? { [lo, hi] }
	}
	asData { ^[\chain, maps.collect(_.asData)] }
	prIsPiecewise { ^maps.every(_.prIsPiecewise) }
	// x through the first n links, and back again
	prThrough { |x, n| n.do { |j| x = maps[j].at(x) }; ^x }
	prPullback { |y, n| n.reverseDo { |j| y = maps[j].invAt(y) }; ^y }
	prEndPolicies { ^[this.prExtendPolicy(\extendBelow), this.prExtendPolicy(\extendAbove)] }
	prFiniteOver { |lo, hi|
		var a = lo, b = hi;
		^ComposedMap(maps.collect { |m|
			var f = m.prFiniteOver(a, b);
			a = f.at(a); b = f.at(b);
			f
		}).bake
	}
	// rebind the chain's outer ends; interior frames are already consistent
	withFrames { |fromFrame, toFrame|
		// guarded: maps[1..0] is a DESCENDING range in sclang, not an empty slice
		var middle = (maps.size > 2).if { maps[1..maps.size - 2] } { [] };
		(maps.size == 1).if { ^ComposedMap([maps.first.withFrames(fromFrame, toFrame)]) };
		^ComposedMap(
			[maps.first.withFrames(fromFrame, maps.first.toFrame)]
			++ middle
			++ [maps.last.withFrames(maps.last.fromFrame, toFrame)])
	}
	// Fuse affine and piecewise-linear chains exactly. All-affine chains become
	// one AffineMap; otherwise pulled-back breakpoints form one AnchorMap.
	bake {
		var bps, xs = [], ys = [], links;
		// bake each link first: a finite MapSeq (or a nested chain) is anchors
		// in disguise. Links that stay symbolic come back identical, so this
		// recursion stops.
		links = maps.collect(_.bake);
		links.any { |l, i| l !== maps[i] }.if { ^ComposedMap(links).bake };
		// reserved: a link that is neither affine nor PL (Cyclic, curved) has
		// no exact PL fusion — leave the whole chain symbolic rather than guess
		maps.every { |m| m.isKindOf(AffineMap) or: { m.isKindOf(AnchorMap) } }.not.if { ^this };
		maps.every(_.isKindOf(AffineMap)).if { ^this.prBakeAffine };
		bps = this.prPullbackXs;
		// keep only strictly increasing pairs: pullback can land two
		// breakpoints on top of each other, which AnchorMap rejects
		bps.do { |x|
			var y = this.at(x);
			(xs.isEmpty or: {
				((x - xs.last) > (1e-12 * max(1.0, x.abs)))
				and: { (y - ys.last) > (1e-12 * max(1.0, y.abs)) }
			}).if { xs = xs.add(x); ys = ys.add(y) }
		};
		xs.isEmpty.if { ^this };
		// AnchorMap needs 2 anchors; a chain that collapsed to one keeps its
		// (constant) slope, so any second point on the input axis will do
		(xs.size < 2).if {
			xs = xs.add(xs.last + 1);
			ys = ys.add(this.at(xs.last));
		};
		^AnchorMap(xs, ys, fromFrame, toFrame,
			this.prExtendPolicy(\extendBelow), this.prExtendPolicy(\extendAbove))
	}
	prBakeAffine {
		var scale = 1, offset = 0;
		maps.do { |m| scale = scale * m.scale; offset = (offset * m.scale) + m.offset };
		^AffineMap(scale, offset, fromFrame, toFrame)
	}
	// every AnchorMap's xs, pulled back through the inverses of the links
	// before it, sorted. Dropped when an upstream \error end refuses the
	// pullback: such a breakpoint is unreachable from the input axis.
	prPullbackXs {
		var raw = [];
		maps.do { |m, i|
			m.isKindOf(AnchorMap).if {
				m.xs.do { |x|
					var v = x, ok = true;
					try { i.reverseDo { |j| v = maps[j].invAt(v) } } { ok = false };
					ok.if { raw = raw.add(v) };
				}
			}
		};
		^raw.sort
	}
	// conservative: \error if ANY link errors on that end, because out there
	// the chain would have run off that link's domain and thrown.
	prExtendPolicy { |selector|
		^maps.any { |m| m.perform(selector) == \error }.if { \error } { \carry }
	}

	// Early range check: each map's range endpoints must sit inside the next
	// map's domain wherever that next map has an \error end. Total inner maps
	// can't be checked this way and are skipped.
	checkComposable {
		maps.doAdjacentPairs { |f, g|
			var r = f.range, d = g.domain;
			(r.notNil and: { d.notNil }).if {
				((g.extendBelow == \error) and: { r[0] < d[0] }).if {
					Error("checkComposable: % range % starts below % domain %"
						.format(f, r, g, d)).throw
				};
				((g.extendAbove == \error) and: { r[1] > d[1] }).if {
					Error("checkComposable: % range % ends above % domain %"
						.format(f, r, g, d)).throw
				};
			}
		};
		^this
	}
	printOn { |stream|
		stream << "ComposedMap(";
		maps.do { |m, i| (i > 0).if { stream << " >> " }; m.printOn(stream) };
		stream << ")"
	}
}

// Concatenate finite-domain cells for `repeats` passes. inf tiles the whole
// real line. Joins are position-continuous, though slope may jump; differing
// input/output widths intentionally accumulate drift. Cells are shapes: their
// origins are ignored, but dimensions must agree. MapSeq begins at (0, 0);
// use place for absolute coordinates.
//
//   MapSeq([barIn5, barIn4], inf)                  // changing meter, forever
//   MapSeq.swing(1.5)                              // Groove.swing as cells
//   MapSeq.modulate(8, 0.1, \sine)                 // sampled wave cell
//   aMap ++ anotherMap                             // finite pair
MapSeq : MonoMap {
	var <cells, <repeats, <inWidths, <outWidths, <inCum, <outCum;
	var <cycleIn, <cycleOut, inLos, outLos;

	*new { |cells, repeats = 1, fromFrame, toFrame, extendBelow, extendAbove|
		^super.new.initMapSeq(cells, repeats, fromFrame, toFrame, extendBelow, extendAbove)
	}

	// ---- Musical cell builders. Cell methods return AnchorMaps; swing,
	// modulate, and groove return infinite beat-axis MapSeqs.

	// Groove.swing semantics: the long note takes ratio/(ratio+1) of the
	// period, so swing(1.5) over 2 beats puts straight beat 1 at grooved 1.2.
	*swingCell { |ratio = 1.5, periodBeats = 2, fromFrame, toFrame|
		var w = periodBeats;
		((ratio.isNumber.not) or: { ratio <= 0 }).if {
			Error("MapSeq.swingCell: ratio must be > 0, got %".format(ratio)).throw
		};
		^AnchorMap(
			[0, w * 0.5, w],
			[0, w * ratio / (ratio + 1), w],
			fromFrame ? \beat, toFrame ? \beat)
	}
	// Sampled PL approximation of Groove's wave displacement (Groove.prI):
	// displacement is the antiderivative of a mean-1 duration multiplier, so
	// it vanishes at both cell ends and the cell preserves its period exactly.
	// nSegments defaults to 16 (~1e-3 absolute vs the closed form at
	// amount 0.2); a closed-form cell class comes only if that ever audibly
	// matters. phase is a CYCLE FRACTION (0..1), as in Groove.
	*waveCell { |periodBeats = 2, amount = 0.2, shape = \sine, phase = 0,
		nSegments = 16, fromFrame, toFrame|
		var w = periodBeats, xs, ys;
		(w.isNumber.not or: { w <= 0 }).if {
			Error("MapSeq.waveCell: periodBeats must be > 0, got %".format(w)).throw
		};
		(amount.abs >= 1).if {
			Error("MapSeq.waveCell: |amount| must be < 1 (%) — at 1 the multiplier "
				"reaches 0 and the cell stops being invertible".format(amount)).throw
		};
		#[\square, \sine, \tri].includes(shape).not.if {
			Error("MapSeq.waveCell: unknown shape %".format(shape)).throw
		};
		xs = (nSegments + 1).collect { |i| w * i / nSegments };
		ys = (nSegments + 1).collect { |i|
			var u = i / nSegments;
			(w * u) + (w * (this.prWaveI(u + phase, amount, shape)
				- this.prWaveI(phase, amount, shape)))
		};
		// endpoints are exact by construction; kill float dust so the tiling
		// joins land on the nominal grid
		ys[0] = 0.0; ys[nSegments] = w.asFloat;
		^AnchorMap(xs, ys, fromFrame ? \beat, toFrame ? \beat)
	}
	// Groove.prI: antiderivative of (multiplier - 1) over one normalized
	// period, mean-zero so prWaveI(0) == prWaveI(1) == 0.
	*prWaveI { |x, amount, shape|
		var t = x - x.floor;
		^switch (shape)
			{ \square } { amount * min(t, 1 - t) }
			{ \sine }   { amount * (1 - cos(2pi * t)) / (2pi) }
			{ \tri }    {
				(t <= 0.5).if(
					{ amount * ((2 * t * t) - t) },
					{ amount * ((-2 * t * t) + (3 * t) - 1) })
			}
	}
	// one or more cells tiled forever on a single beat axis == a Groove
	*groove { |cells, fromFrame, toFrame|
		var f = fromFrame ?? { MapFrame(\beat) };
		^MapSeq(cells.asArray, inf, f, toFrame ? f)
	}
	*swing { |ratio = 1.5, periodBeats = 2, fromFrame, toFrame|
		^this.groove([this.swingCell(ratio, periodBeats)], fromFrame, toFrame)
	}
	*modulate { |periodBeats = 2, amount = 0.2, shape = \sine, phase = 0,
		nSegments = 16, fromFrame, toFrame|
		^this.groove(
			[this.waveCell(periodBeats, amount, shape, phase, nSegments)],
			fromFrame, toFrame)
	}

	// Coerce supported legacy cells through asMonoMap.
	initMapSeq { |someCells, someRepeats, inF, outF, below, above|
		var inDims, outDims, inD, outD;
		cells = someCells.asArray.collect { |c|
			(c.isKindOf(MonoMap) or: { c.respondsTo(\asMonoMap).not }).if({ c }, { c.asMonoMap })
		};
		(cells.size < 1).if { Error("MapSeq: need at least one cell").throw };
		cells.do { |c|
			c.isKindOf(MonoMap).not.if {
				Error("MapSeq: cells must be MonoMaps, got %".format(c.class)).throw
			};
			c.domain.isNil.if {
				Error("MapSeq: cells must have a finite domain — % is total".format(c)).throw
			};
		};
		repeats = someRepeats ? 1;
		((repeats == inf) or: { repeats.isInteger and: { repeats > 0 } }).not.if {
			Error("MapSeq: repeats must be a positive integer or inf, got %"
				.format(repeats)).throw
		};
		// cells are shapes: only the dimensions have to agree (\any is the
		// wildcard)
		inDims = cells.collect { |c| c.fromFrame.dimension }.reject { |d| d == \any };
		outDims = cells.collect { |c| c.toFrame.dimension }.reject { |d| d == \any };
		(inDims.asSet.size > 1).if {
			Error("MapSeq: cells disagree on the input dimension %".format(inDims)).throw
		};
		(outDims.asSet.size > 1).if {
			Error("MapSeq: cells disagree on the output dimension %".format(outDims)).throw
		};
		inD = inDims.isEmpty.if { \any } { inDims.first };
		outD = outDims.isEmpty.if { \any } { outDims.first };

		inLos = cells.collect { |c| c.domain[0] };
		outLos = cells.collect { |c| c.at(c.domain[0]) };
		inWidths = cells.collect { |c| c.domain[1] - c.domain[0] };
		outWidths = cells.collect { |c, i| c.at(c.domain[1]) - outLos[i] };
		[inWidths, outWidths].do { |ws|
			ws.do { |w|
				(w <= 0).if {
					Error("MapSeq: cell widths must be > 0 (got %)".format(w)).throw
				}
			}
		};
		// cumulative tile starts, size n+1; last entry is the cycle width
		inCum = ([0] ++ inWidths).integrate;
		outCum = ([0] ++ outWidths).integrate;
		cycleIn = inCum.last;
		cycleOut = outCum.last;

		fromFrame = this.prAsFrame(inF, inD);
		toFrame = this.prAsFrame(outF, outD);
		this.prSetPolicy(below, above);
	}

	domain { ^(repeats == inf).if { nil } { [0, repeats * cycleIn] } }
	// inf is written as a Symbol: a text archive has no reliable spelling for it
	asData {
		^[\seq, cells.collect(_.asData), (repeats == inf).if { \inf } { repeats },
			this.prFrameData, [extendBelow, extendAbove]]
	}
	prIsPiecewise { ^cells.every(_.prIsPiecewise) }
	/* Whole cycles covering [lo, hi], as anchors. trim on a cell turns one that
	   only bakes over a finite range (it holds an infinite MapSeq) into anchors;
	   cells are shapes, so renumbering its input costs nothing. */
	prFiniteOver { |lo, hi|
		var first = 0, n = repeats, b;
		(repeats == inf).if {
			first = (lo / cycleIn).floor;
			n = ((hi / cycleIn).ceil - first).max(1).asInteger
		};
		b = MapSeq(cells.collect(_.trim), n, fromFrame, toFrame).bake;
		b.isKindOf(AnchorMap).not.if {
			Error("MapSeq.trim: the cells do not flatten to anchors (got %)"
				.format(b.class)).throw
		};
		^AnchorMap(b.xs + (first * cycleIn), b.ys + (first * cycleOut), fromFrame, toFrame)
	}

	at { |x|
		var p, local, k, hiIn;
		(repeats != inf).if {
			hiIn = repeats * cycleIn;
			(x < 0).if {
				(extendBelow == \error).if { this.prExtensionError(x, \below) };
				^cells.first.at(inLos.first + x) - outLos.first
			};
			(x > hiIn).if {
				(extendAbove == \error).if { this.prExtensionError(x, \above) };
				// past the end: keep going through the LAST cell (each pass runs
				// the whole list, so that is always cells.last)
				^((repeats - 1) * cycleOut) + outCum[cells.size - 1]
					+ (cells.last.at(inLos.last + (x - hiIn) + inWidths.last)
						- outLos.last)
			};
		};
		// floor division so negative x tiles too (the old Groove was total)
		p = (x / cycleIn).floor;
		((repeats != inf) and: { p >= repeats }).if { p = repeats - 1 };
		local = x - (p * cycleIn);
		k = this.prTile(inCum, local);
		^(p * cycleOut) + outCum[k]
			+ (cells[k].at(inLos[k] + (local - inCum[k])) - outLos[k])
	}

	invAt { |y|
		var p, local, k, hiOut;
		(repeats != inf).if {
			hiOut = repeats * cycleOut;
			(y < 0).if {
				(extendBelow == \error).if { this.prRangeError(y, \below) };
				^cells.first.invAt(outLos.first + y) - inLos.first
			};
			(y > hiOut).if {
				(extendAbove == \error).if { this.prRangeError(y, \above) };
				^((repeats - 1) * cycleIn) + inCum[cells.size - 1]
					+ (cells.last.invAt(outLos.last + (y - hiOut) + outWidths.last)
						- inLos.last)
			};
		};
		p = (y / cycleOut).floor;
		((repeats != inf) and: { p >= repeats }).if { p = repeats - 1 };
		local = y - (p * cycleOut);
		k = this.prTile(outCum, local);
		^(p * cycleIn) + inCum[k]
			+ (cells[k].invAt(outLos[k] + (local - outCum[k])) - inLos[k])
	}

	// the tiling is increasing, so a per-end policy keeps its side
	inverse {
		^MapSeq(cells.collect(_.inverse), repeats, toFrame, fromFrame,
			extendBelow, extendAbove)
	}
	withFrames { |fromFrame, toFrame|
		^MapSeq(cells, repeats, fromFrame, toFrame, extendBelow, extendAbove)
	}

	// ---- Non-mutating cell editing. Reconstruction revalidates the new cells.
	replaceCell { |i, cell|
		((i.isNumber.not) or: { i.asInteger != i }
			or: { i < 0 } or: { i >= cells.size }).if {
				Error("MapSeq.replaceCell: index % is out of range 0..%"
					.format(i, cells.size - 1)).throw
		};
		^MapSeq(cells.copy.put(i.asInteger, cell), repeats,
			fromFrame, toFrame, extendBelow, extendAbove)
	}
	// func.(cell, index) -> cell
	collectCells { |func|
		^MapSeq(cells.collect { |c, i| func.value(c, i) }, repeats,
			fromFrame, toFrame, extendBelow, extendAbove)
	}

	/* A cell period is its exact mean tempo: the seam reads the cell nearest
	   it, whatever rubato the cell holds inside. */
	prSeamSlopeOut { |before = 0| ^outWidths.last / inWidths.last }
	prSeamSlopeIn { |after = 0| ^outWidths.first / inWidths.first }

	/* easeTo with this sequence as the receiver: its last cell period is the
	   entry tempo, and with flatten < 1 its cycle continues across the window
	   so the groove can morph. Needs finite repeats. */
	easeTo { |other, before = 1, after = 0, q = 2, amount = 1, w, oversample = 32,
		flatten = 1|
		var baked = this.bake;
		baked.isKindOf(AnchorMap).not.if {
			Error("MapSeq.easeTo: this sequence does not bake to anchors (infinite "
				"repeats?); give it finite repeats").throw
		};
		^baked.prEaseTo(other, before, after, q, amount, w, oversample, flatten, this)
	}

	// Finite tilings of PL cells flatten to one AnchorMap: translate each
	// cell's anchors by its cumulative offsets and drop the duplicated joins.
	// Infinite repeats cannot be finite anchors, and a cell that does not bake
	// to a PL map of the same width keeps the structure symbolic.
	bake {
		var baked, xs = [], ys = [], ok = true;
		(repeats == inf).if { ^this };
		baked = cells.collect(_.bake);
		baked.do { |b, k|
			(b.isKindOf(AnchorMap)
				and: { ((b.xs.last - b.xs.first) - inWidths[k]).abs < 1e-9 }
				and: { ((b.ys.last - b.ys.first) - outWidths[k]).abs < 1e-9 }).not.if {
					ok = false
				}
		};
		ok.not.if { ^this };
		repeats.do { |p|
			baked.do { |b, k|
				var xoff = (p * cycleIn) + inCum[k] - b.xs.first;
				var yoff = (p * cycleOut) + outCum[k] - b.ys.first;
				b.xs.do { |x, i|
					var xv = x + xoff, yv = b.ys[i] + yoff;
					// joins land on top of the previous cell's last anchor
					(xs.isEmpty or: {
						((xv - xs.last) > (1e-12 * max(1.0, xv.abs)))
						and: { (yv - ys.last) > (1e-12 * max(1.0, yv.abs)) }
					}).if { xs = xs.add(xv); ys = ys.add(yv) }
				}
			}
		};
		(xs.size < 2).if { ^this };
		^AnchorMap(xs, ys, fromFrame, toFrame, extendBelow, extendAbove)
	}

	// greatest i in 0..size-2 with cum[i] <= v (binary search, prSegment's twin)
	prTile { |cum, v|
		var lo = 0, hi = cum.size - 2, mid;
		while { lo < hi } {
			mid = (lo + hi + 1) div: 2;
			(cum[mid] <= v).if { lo = mid } { hi = mid - 1 };
		};
		^lo
	}
	prRangeError { |y, end|
		Error("%: % outside range % (% end is \\error)"
			.format(this.class, y, this.range, end)).throw
	}
	printOn { |stream|
		stream << "MapSeq(" << cells.size << " cells, cycle " << cycleIn
			<< "->" << cycleOut << ", repeats " << repeats << ")"
	}
}

// Function-backed map. The caller supplies both directions and guarantees
// monotonicity. The domain declares the trusted interval: \carry trusts calls
// outside it; \error refuses them. FunctionMaps cannot fuse; sample explicitly
// approximates one as anchors.
FunctionMap : MonoMap {
	var <func, <invFunc, prDomain, prRange;
	*new { |func, invFunc, domain, fromFrame, toFrame, extendBelow, extendAbove|
		^super.new.initFunctionMap(func, invFunc, domain, fromFrame, toFrame,
			extendBelow, extendAbove)
	}
	// design-doc spelling; same thing
	*fromFunction { |func, invFunc, domain, fromFrame, toFrame, extendBelow, extendAbove|
		^this.new(func, invFunc, domain, fromFrame, toFrame, extendBelow, extendAbove)
	}
	initFunctionMap { |f, fInv, aDomain, inF, outF, below, above|
		func = f; invFunc = fInv;
		(func.isNil or: { invFunc.isNil }).if {
			Error("FunctionMap: needs both directions — "
				"a map with no inverse is not a MonoMap").throw
		};
		aDomain.notNil.if {
			prDomain = aDomain.asArray.collect(_.asFloat);
			(prDomain.size != 2).if {
				Error("FunctionMap: domain must be [lo, hi], got %".format(aDomain)).throw
			};
			(prDomain[1] < prDomain[0]).if {
				Error("FunctionMap: domain % is empty".format(prDomain)).throw
			};
		};
		fromFrame = this.prAsFrame(inF);
		toFrame = this.prAsFrame(outF);
		this.prSetPolicy(below, above);
	}
	domain { ^prDomain }
	prFiniteOver { |lo, hi|
		Error("FunctionMap.trim: a function has no anchors to cut. Freeze it with "
			".sample(n) first").throw
	}
	// cached: each end costs a call into the wrapped function
	range { ^prDomain !? { prRange ?? { prRange = [func.value(prDomain[0]), func.value(prDomain[1])] } } }

	at { |x|
		prDomain.notNil.if {
			((x < prDomain[0]) and: { extendBelow == \error }).if {
				this.prExtensionError(x, \below)
			};
			((x > prDomain[1]) and: { extendAbove == \error }).if {
				this.prExtensionError(x, \above)
			};
		};
		^func.value(x)
	}
	// the guard is on the OUTPUT axis here; the map is increasing, so below
	// stays below (same convention as AnchorMap.inverse)
	invAt { |y|
		var r = this.range;
		r.notNil.if {
			((y < r[0]) and: { extendBelow == \error }).if { this.prRangeError(y, \below) };
			((y > r[1]) and: { extendAbove == \error }).if { this.prRangeError(y, \above) };
		};
		^invFunc.value(y)
	}
	inverse {
		^FunctionMap(invFunc, func, this.range, toFrame, fromFrame,
			extendBelow, extendAbove)
	}
	withFrames { |fromFrame, toFrame|
		^FunctionMap(func, invFunc, prDomain, fromFrame, toFrame,
			extendBelow, extendAbove)
	}

	// Approximate the function with n uniform segments. Unlike bake, this is not exact.
	sample { |n = 128|
		var lo, hi, xs;
		prDomain.isNil.if {
			Error("FunctionMap.sample: needs a finite domain to sample over").throw
		};
		(n.isNumber.not or: { n.asInteger != n } or: { n < 1 }).if {
			Error("FunctionMap.sample: n must be a positive integer, got %".format(n)).throw
		};
		# lo, hi = prDomain;
		(hi <= lo).if {
			Error("FunctionMap.sample: domain % has no width".format(prDomain)).throw
		};
		xs = (n + 1).collect { |i| lo + ((hi - lo) * i / n) };
		xs[n] = hi;   // no rounding drift on the far end
		^AnchorMap(xs, xs.collect { |x| func.value(x) },
			fromFrame, toFrame, extendBelow, extendAbove)
	}

	prRangeError { |y, end|
		Error("%: % outside range % (% end is \\error)"
			.format(this.class, y, this.range, end)).throw
	}
	printOn { |stream|
		stream << "FunctionMap(" << (prDomain ?? { "total" }) << ")"
	}
}

// Legacy TempoMap bridge. The result is a snapshot with invertible extension.
+ TempoMap {
	// Snapshot beats/durs. Defaults to \carry because clamping is not invertible.
	asMonoMap { |fromFrame, toFrame, extendBelow, extendAbove|
		^AnchorMap.fromSpans(beats, durs,
			fromFrame: fromFrame ? \beat, toFrame: toFrame ? \sec,
			extendBelow: extendBelow, extendAbove: extendAbove)
	}
}

// Exact linear-anchor snapshot of a MIDIItemTempoMap.
+ MIDIItemTempoMap {
	/* Snapshot beat -> sec. \relative starts seconds at the first anchor;
	   \absolute adds t0. The seconds frame records which, so warpTo can refuse
	   a relative map. Curved maps require allowCurved, which explicitly discards
	   the curve and keeps its linear anchors. */
	asMonoMap { |fromFrame, toFrame, origin = \relative, allowCurved = false,
		extendBelow, extendAbove|
		var ys = times.asArray;
		#[\relative, \absolute].includes(origin).not.if {
			Error("MIDIItemTempoMap.asMonoMap: origin must be \\relative or "
				"\\absolute, got %".format(origin)).throw
		};
		(curved and: { allowCurved.not }).if {
			Error("MIDIItemTempoMap.asMonoMap: this map is curved (curveAmount %) and "
				"the snapshot would keep only its linear anchors. Pass allowCurved: true "
				"to drop the curve deliberately.".format(curveAmount)).throw
		};
		(origin == \absolute).if { ys = ys + t0 };
		^AnchorMap.fromAnchors(
			[0] ++ beats.asArray.integrate, ys,
			fromFrame: fromFrame ? \beat,
			toFrame: toFrame ?? { MapFrame(\sec, origin) },
			extendBelow: extendBelow, extendAbove: extendAbove)
	}
}

// Reverse bridge for legacy consumers that require AnchorTempoMap.
+ MonoMap {
	/* Plot through the legacy plotter: same arguments as
	   MIDIItemTempoMap.plotTempo. Refuses what asAnchorTempoMap refuses. */
	plotTempo { |subdiv = 1, name, domain = \beats, minRange = 1|
		^this.asAnchorTempoMap.plotTempo(subdiv, name, domain, minRange)
	}
	// Bake exact finite anchors into a new AnchorTempoMap. Symbolic or infinite
	// maps are refused rather than sampled silently. rebase shifts the first
	// seconds anchor to zero for an EventList clock. Leave it false for warpTo,
	// which needs the take-absolute first timestamp as t0.
	asAnchorTempoMap { |rebase = false|
		var baked = this.bake, times, beats;
		baked.isKindOf(AnchorMap).not.if {
			baked.isKindOf(AffineMap).if {
				Error(
					"cant make AnchorMap from AffineMap - Slice a finite region first, "
					"e.g. AnchorMap([lo, hi], [map.at(lo), map.at(hi)], map.fromFrame, map.toFrame)."
				).throw
			};
			Error("MonoMap.asAnchorTempoMap: % stayed symbolic under bake (a FunctionMap "
				"link cannot fuse, and a MapSeq with infinite repeats has no finite anchor "
				"table). Cut an infinite MapSeq with .trim(from, to); freeze a FunctionMap "
				"with .sample(n)"
				.format(baked.class)).throw
		};
		// Orientation comes from the frame DIMENSIONS, never from a guess about
		// which array "looks like" seconds. \any (an unbound shape) is refused
		// along with beat->beat grooves: binding real axes is withFrames' job.
		baked.mapsDimensions(\beat, \sec).if { beats = baked.xs; times = baked.ys } {
			baked.mapsDimensions(\sec, \beat).if { times = baked.xs; beats = baked.ys } {
				Error("MonoMap.asAnchorTempoMap: an AnchorTempoMap is a beat<->sec map, but "
					"this one maps % -> %. Bind the real axes with withFrames(fromFrame, "
					"toFrame)"
					.format(baked.fromFrame.dimension, baked.toFrame.dimension)).throw
			}
		};
		rebase.if { times = times - times.first };
		^AnchorTempoMap(times, beats)
	}
}

+ SequenceableCollection {
	/* An array of maps as a MapSeq repeated `repeats` times: [a, b].mq(4).
	   Not .q: on an Array that is Pseq, a pattern OF maps. */
	mq { |repeats = 1| ^MapSeq(this, repeats) }
}
