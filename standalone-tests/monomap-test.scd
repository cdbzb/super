// MonoMap core suite (tempomap-v2-design.md step 1). Pure language.
// Run: /Applications/SuperCollider.app/Contents/MacOS/sclang standalone-tests/monomap-test.scd
(
var h = (thisProcess.nowExecutingPath.dirname +/+ "test-helpers.scd").load;
var assert = h[\assert], assertClose = h[\assertClose], assertArr = h[\assertArr];
var throws = { |fn| var t = false; try { fn.value } { t = true }; t };

// Frames are dimensions now: these names only document intent.
var beatF = MapFrame(\beat);
var secF = MapFrame(\sec);
var listF = MapFrame(\beat);

// m1: beat_item -> sec, anchors (0,2,4) -> (0,1,4); slopes 0.5 then 1.5
var m1 = AnchorMap([0, 2, 4], [0, 1, 4], beatF, secF);
var aff = AffineMap(2, 1, secF, listF);
var wallF = MapFrame(\sec);
var c, p, g, spans, b, ch, n2;
var ms, ms2, cellA, cellB, sw, gr, sn, gsn, dr, cat;
var m5, cv0, cv1, cv05, q0, q1, qw, qwd, jit, tm, varOf, widths, drifty, dd, jr, jdd;
var lg, lgOld, lgC;
var fm, fmT, fmS, mkNote, fxNotes, fxPlayer, tk1, tk2, mit, mitM, mitA, mitC;
var sl, sp, mOff, tsId, qs, st, pt, ssl, stm, msq, mcells;
var ad, atm, atmInv, atmR, elT, tmPass, elC, tEnvC;
var sb, elS;

// ---- MapFrame ----
assert.(MapFrame(\beat) == MapFrame(\beat), "frame value equality");
assert.((MapFrame(\beat) == MapFrame(\sec)).not, "frames differ by dimension");
assert.((MapFrame(\sec, \relative) == MapFrame(\sec)).not, "frames differ by origin note");
assert.(MapFrame(\sec, \relative).isRelative and: { MapFrame(\sec).isRelative.not },
	"isRelative reads the origin note");
assert.(MapFrame(\sec, \relative).unifies(MapFrame(\sec, \absolute)),
	"unifies ignores the origin note");
assert.(MapFrame(\any).unifies(MapFrame(\sec)) and: { MapFrame(\beat).unifies(MapFrame(\any)) },
	"\\any unifies with any dimension");
assert.(MapFrame(\beat).unifies(MapFrame(\sec)).not, "dimensions must agree to unify");
assert.(throws.({ MapFrame(\beat, \take3) }), "a stale tag argument is refused loudly");
assert.((AffineMap(2, 0, \beat, \beat) >> AffineMap(0.5, 1, \beat, \sec)).at(2) == 3,
	"independently built maps compose when their dimensions meet");

// ---- AffineMap ----
assertClose.(aff.at(3), 7, "affine at");
assertClose.(aff.invAt(7), 3, "affine invAt");
assertClose.(aff.inverse.at(7), 3, "affine inverse.at");
assert.(aff.inverse.fromFrame == listF and: { aff.inverse.toFrame == secF },
	"affine inverse swaps frames");
assert.(aff.domain.isNil, "affine is total");
assert.(throws.({ AffineMap(0, 1) }), "affine rejects scale <= 0");

// ---- AnchorMap ----
assertClose.(m1.at(0), 0, "anchor at first anchor");
assertClose.(m1.at(2), 1, "anchor at middle anchor");
assertClose.(m1.at(4), 4, "anchor at last anchor");
assertClose.(m1.at(1), 0.5, "interior lerp, first segment");
assertClose.(m1.at(3), 2.5, "interior lerp, second segment");
assertClose.(m1.at(-2), -1, "carry below at first-segment slope");
assertClose.(m1.at(5), 5.5, "carry above at last-segment slope");
assertClose.(m1.invAt(2.5), 3, "invAt");
assertClose.(m1.invAt(5.5), 5, "invAt past domain (carry)");
assert.(m1.inverse.fromFrame == secF and: { m1.inverse.toFrame == beatF },
	"anchor inverse swaps frames");
assertClose.(m1.inverse.at(m1.at(1.7)), 1.7, "roundtrip through inverse");
assertArr.(m1.domain, [0, 4], "domain from anchors");
assertArr.(m1.range, [0, 4], "range from anchors");
assert.(throws.({ AnchorMap([0, 2, 1], [0, 1, 2]) }), "rejects non-increasing xs");
assert.(throws.({ AnchorMap([0, 1], [0]) }), "rejects size mismatch");
assert.(throws.({ AnchorMap([0], [0]) }), "rejects single anchor");

g = AnchorMap([0, 2, 4], [0, 1, 4], beatF, secF, \error, \error);
assert.(throws.({ g.at(-1) }), "\\error below end throws");
assert.(throws.({ g.at(5) }), "\\error above end throws");
assertClose.(g.at(3), 2.5, "\\error map fine inside domain");

g = AnchorMap.fromSpans([2, 2], [1, 3], fromFrame: beatF, toFrame: secF);
assertArr.(g.xs, [0, 2, 4], "fromSpans xs = cumulative spans");
assertArr.(g.ys, [0, 1, 4], "fromSpans ys = cumulative spans");
assertClose.(g.at(3), m1.at(3), "fromSpans same map as fromAnchors");
assert.(g.fromFrame == beatF and: { g.toFrame == secF },
	"fromSpans binds frames passed as keyword args");
g = AnchorMap.fromAnchors([0, 2, 4], [0, 1, 4], fromFrame: beatF, toFrame: secF);
assert.(g.fromFrame == beatF and: { g.toFrame == secF },
	"fromAnchors binds frames passed as keyword args");
g = AnchorMap.fromSpans([2, 2], [1, 3], fromFrame: beatF, toFrame: secF, extendAbove: \error);
assert.(throws.({ g.at(5) }), "fromSpans binds extendAbove passed as keyword arg");
assertClose.(g.at(3), 2.5, "keyword-built \\error map fine inside domain");

// ---- compose ----
assert.(throws.({ m1 >> AffineMap(1, 0, listF, secF) }), "dimension mismatch refuses compose");
c = m1 >> aff;
assertClose.(c.at(3), 6, "composed at (2.5 * 2 + 1)");
assertClose.(c.invAt(6), 3, "composed invAt");
assertClose.(c.inverse.at(6), 3, "inverse of composition");
assert.(c.fromFrame == beatF and: { c.toFrame == listF }, "composed frames = outer ends");
assert.((c >> AffineMap(1, 0, listF, beatF)).maps.size == 3,
	"nested composition flattens");

// ---- place ----
p = m1.place(10, 100);
assertClose.(p.at(13), 102.5, "place shifts both origins");
assertClose.(p.invAt(102.5), 13, "placed invAt");
assert.(p.fromFrame.dimension == \beat and: { p.toFrame.dimension == \sec },
	"place keeps the dimensions");
assert.(AnchorMap([0, 1], [0, 1], \beat, MapFrame(\sec, \relative)).place(0, 5)
	.toFrame.isRelative.not, "place drops the relative note on its outer frame");

// ---- span mapping ----
spans = m1.warp([1, 1, 1, 1]);
assertArr.(spans, [0.5, 0.5, 1.5, 1.5], "warp from 0");
assertArr.(m1.warp([1, 1, 1, 1], from: 1), [0.5, 1.5, 1.5, 1.5],
	"warp is position-dependent");
assertArr.(m1.unwarp(spans), [1, 1, 1, 1], "unwarp inverts warp");
assert.(m1.warp([1, 1, 1, 1, 1, 1]).size == 6, "warp preserves length past domain");
assertArr.((m1 >> aff).warp([1, 1]), [1, 1], "span mapping through a composition");

// ---- frame-dispatched sugar ----
assertClose.(m1.timeAt(3), 2.5, "timeAt on beat->sec = at");
assertClose.(m1.beatAt(2.5), 3, "beatAt on beat->sec = invAt");
assertClose.(m1.inverse.timeAt(3), 2.5, "timeAt on sec->beat = invAt");
assertClose.(m1.inverse.beatAt(2.5), 3, "beatAt on sec->beat = at");
g = AnchorMap([0, 1, 2], [0, 1.2, 2], beatF, beatF);   // beat->beat, same frame
assert.(throws.({ g.timeAt(1) }), "timeAt refuses a beat->beat map");
assert.(g.mapsDimensions(\beat, \beat), "mapsDimensions inspects frames");

// ---- withFrames (shape reuse by explicit rebinding) ----
g = m1.withFrames(listF, secF);
assertClose.(g.at(3), m1.at(3), "withFrames keeps the mapping");
assert.(g.fromFrame == listF, "withFrames rebinds the input axis");
assert.(throws.({ m1 >> AffineMap(1, 0, listF, secF) }),
	"a sec output still refuses a beat input");
assert.((g >> AffineMap(1, 0, secF, listF)).notNil, "rebound copy composes on new axes");
g = AffineMap(2, 0, beatF, secF).withFrames(listF, secF);
assertClose.(g.at(3), 6, "affine withFrames keeps scale/offset");
g = (m1 >> aff).withFrames(listF, MapFrame(\sec, \relative));
assertClose.(g.at(3), 6, "composed withFrames keeps the chain's values");
assert.(g.fromFrame == listF and: { g.toFrame.isRelative },
	"composed withFrames rebinds only the outer ends");

// ---- checkComposable ----
g = AnchorMap([0, 10], [0, 10], secF, listF, \error, \error);
assert.((m1 >> g).checkComposable.notNil, "checkComposable passes when range fits");
g = AnchorMap([1, 3], [1, 3], secF, listF, \carry, \error);
assert.(throws.({ (m1 >> g).checkComposable }), "checkComposable catches range overrun");

// ---- bake (exact PL fusion) ----
assert.(aff.bake === aff, "MonoMap.bake default returns self (affine)");
assert.(m1.bake === m1, "MonoMap.bake default returns self (anchor)");

ch = m1 >> aff;
b = ch.bake;
assert.(b.isKindOf(AnchorMap), "anchor >> affine bakes to an AnchorMap");
assertArr.(m1.xs.collect { |x| b.at(x) }, m1.xs.collect { |x| ch.at(x) },
	"baked values exact at the contributing anchors", 1e-12);
assert.(h[\maxErrOver].(-3, 7, { |t| (b.at(t) - ch.at(t)).abs }, 500) < 1e-9,
	"baked chain matches on a grid past both ends (carry too)");
assert.(b.fromFrame == beatF and: { b.toFrame == listF }, "baked frames = chain outer ends");
assert.((b >> AffineMap(1, 0, listF, beatF)).notNil, "baked map composes where the chain did");
assert.(b.extendBelow == \carry and: { b.extendAbove == \carry },
	"all-\\carry chain bakes to \\carry");
assert.(h[\maxErrOver].(-2, 12, { |t| (b.inverse.at(t) - ch.inverse.at(t)).abs }, 500) < 1e-9,
	"baked inverse matches the chain's inverse");

ch = AffineMap(0.5, 3, beatF, secF) >> m1.inverse.withFrames(secF, listF);
assert.(ch.bake.isKindOf(AnchorMap), "affine >> anchor bakes to an AnchorMap");
assert.(h[\maxErrOver].(-4, 10, { |t| (ch.bake.at(t) - ch.at(t)).abs }, 500) < 1e-9,
	"affine >> anchor grid match");

ch = AffineMap(0.5, 3, beatF, secF) >> aff;
assert.(ch.bake.isKindOf(AffineMap), "all-affine chain bakes to an AffineMap");
assertClose.(ch.bake.at(4), ch.at(4), "all-affine bake keeps the values", 1e-12);
assert.(ch.bake.fromFrame == beatF and: { ch.bake.toFrame == listF },
	"all-affine baked frames = chain outer ends");

// three links: m1.xs (3) + n2.xs (4) pull back to 7 raw breakpoints, one duplicate
n2 = AnchorMap([0, 3, 6, 11], [0, 2, 5, 12], listF, wallF);
ch = m1 >> aff >> n2;
b = ch.bake;
assert.(h[\maxErrOver].(-2, 8, { |t| (b.at(t) - ch.at(t)).abs }, 1000) < 1e-9,
	"three-link chain grid match");
assert.(b.xs.size <= (m1.xs.size + n2.xs.size),
	"three-link bake deduped (% anchors from %+%)".format(b.xs.size, m1.xs.size, n2.xs.size));

g = AnchorMap([0, 2, 4], [0, 1, 4], beatF, secF, \error, \carry);
b = (g >> aff).bake;
assert.(b.extendBelow == \error and: { b.extendAbove == \carry },
	"\\error end propagates through bake, \\carry end does not");
assert.(throws.({ b.at(-1) }), "baked \\error end throws out there");
assertClose.(b.at(3), (g >> aff).at(3), "baked \\error map fine inside domain", 1e-12);

b = p.bake;   // p = m1.place(10, 100): affine adapter >> m1 >> affine adapter
assert.(b.isKindOf(AnchorMap), "place bakes to a single AnchorMap");
assert.(h[\maxErrOver].(5, 20, { |t| (b.at(t) - p.at(t)).abs }, 500) < 1e-9,
	"baked place matches the placed chain");

// ---- MapSeq: tiling (changing meter, two cells of different widths) ----
cellA = AnchorMap([0, 1, 3], [0, 1.5, 3]);   // in 3, out 3, bent at 1
cellB = AnchorMap([0, 2], [0, 2]);           // in 2, out 2, straight
ms = MapSeq([cellA, cellB], inf, beatF, listF);
assert.(ms.domain.isNil, "MapSeq repeats: inf is total");
assertClose.(ms.at(0), 0, "MapSeq at the origin");
assertClose.(ms.at(1), 1.5, "MapSeq inside the first cell");
assertClose.(ms.at(3), 3, "MapSeq at a cell join");
assertClose.(ms.at(5), 5, "MapSeq at the cycle boundary");
assertClose.(ms.at(6), 6.5, "MapSeq second tile, first cell");
assertClose.(ms.at(11), 11.5, "MapSeq third tile");
assertClose.(ms.at(-5), -5, "MapSeq negative x, cycle boundary");
assertClose.(ms.at(-4), -3.5, "MapSeq negative x tiles periodically");
assertClose.(ms.at(-2), -2, "MapSeq negative x at a cell join");
assertClose.(ms.at(6) - ms.at(1), 5, "MapSeq advances one cycle per cycle");
assertClose.(ms.invAt(2.025), 1.7, "MapSeq invAt, known value");
assertClose.(ms.invAt(-3.5), -4, "MapSeq invAt on a negative tile");
assertClose.(ms.invAt(ms.at(1.7)), 1.7, "MapSeq roundtrip at.invAt");

// drift: in width 2, out width 3 tiles into a steady stretch
dr = MapSeq([AnchorMap([0, 2], [0, 3])], inf);
assertArr.([-2, -1, 0, 1, 2, 3].collect { |k| dr.at(2 * k) }, [-6, -3, 0, 3, 6, 9],
	"drift cell: at(2k) == 3k across tiles");
assertClose.(dr.invAt(9), 6, "drift cell invAt");

// ---- cells vs the old Groove ----
sw = MapSeq.swing(1.5);
gr = Groove.swing(1.5);
assertClose.(sw.at(1), 1.2, "swing cell: straight 1 lands on grooved 1.2", 1e-12);
assertArr.(
	[0, 0.5, 1, 1.5, 2, 3, 3.5, -0.5, -1.5].collect { |x| sw.at(x) },
	[0, 0.5, 1, 1.5, 2, 3, 3.5, -0.5, -1.5].collect { |x| gr.mapBeat(x) },
	"swing MapSeq matches Groove.swing(1.5) exactly (PL vs PL)", 1e-12);
assertArr.(sw.warp([1, 1, 1, 1]), [1.2, 0.8, 1.2, 0.8], "swing spans are 60:40");
assertClose.(sw.warp([1, 1, 1, 1]).sum, 4,
	"mean span over a whole period == the straight span (no drift)");
assert.(sw.warp([1, 1, 1, 1, 1]).size == 5, "warp through a MapSeq keeps length");

sn = MapSeq.modulate(4, 0.15, \sine);
gsn = Groove.modulate(4, 0.15, \sine);
assert.(h[\maxErrOver].(-8, 8, { |t| (sn.at(t) - gsn.mapBeat(t)).abs }, 800) < 1e-2,
	"sampled sine cell tracks Groove.modulate within sampling tolerance");
assertArr.([-8, -4, 0, 4, 8].collect { |x| sn.at(x) }, [-8, -4, 0, 4, 8],
	"sine cell exact at the cell endpoints (zero displacement)", 1e-12);
assertClose.(sn.invAt(sn.at(2.3)), 2.3, "sine cell roundtrip");
sn = MapSeq.modulate(2, 0.3, \tri);
gsn = Groove.modulate(2, 0.3, \tri);
assert.(h[\maxErrOver].(-4, 6, { |t| (sn.at(t) - gsn.mapBeat(t)).abs }, 500) < 1e-2,
	"sampled tri cell tracks Groove.modulate");

// ---- finite repeats: domain and per-end extension ----
ms2 = MapSeq([cellA, cellB], 2, beatF, listF);
assertArr.(ms2.domain, [0, 10], "finite MapSeq domain is repeats * cycle");
assertArr.(ms2.range, [0, 10], "finite MapSeq range");
assertClose.(ms2.at(6), 6.5, "finite MapSeq inside the second pass");
assertClose.(ms2.at(10), 10, "finite MapSeq at the domain end");
assertClose.(ms2.at(12), 12, "carry above at the last cell's boundary slope");
assertClose.(ms2.at(-1), -1.5, "carry below at the first cell's boundary slope");
assertClose.(ms2.invAt(12), 12, "carry above through invAt");
g = MapSeq([cellA, cellB], 2, beatF, listF, \error, \error);
assert.(throws.({ g.at(-1) }), "MapSeq \\error below end throws");
assert.(throws.({ g.at(11) }), "MapSeq \\error above end throws");
assert.(throws.({ g.invAt(11) }), "MapSeq \\error end throws through invAt");
assertClose.(g.at(6), 6.5, "\\error MapSeq fine inside domain");

// ---- inverse / withFrames ----
g = ms.inverse;
assertClose.(g.at(2.025), 1.7, "MapSeq inverse values");
assert.(g.fromFrame == listF and: { g.toFrame == beatF }, "MapSeq inverse swaps frames");
assertClose.(g.at(ms.at(-4)), -4, "MapSeq inverse over a negative tile");
g = ms.withFrames(listF, beatF);
assertClose.(g.at(6), ms.at(6), "MapSeq withFrames keeps the mapping");
assert.(g.fromFrame == listF and: { g.toFrame == beatF }, "MapSeq withFrames rebinds frames");

// ---- ++ (finite-pair sugar) ----
cat = AnchorMap([0, 2], [0, 1], beatF, secF) ++ AnchorMap([0, 4], [0, 2]);
assert.(cat.isKindOf(MapSeq), "++ builds a MapSeq");
assertArr.(cat.domain, [0, 6], "++ domain is the sum of the cell widths");
assertClose.(cat.at(2), 1, "++ value where the first map ended");
assertClose.(cat.at(4), 2, "++ second map continues from there");
assertClose.(cat.at(6), 3, "++ value at the far end");
assert.(cat.fromFrame == beatF and: { cat.toFrame == secF },
	"++ keeps the left operand's frames");
assert.(throws.({ AnchorMap([0, 2], [0, 1]) ++ AffineMap(2, 0) }),
	"++ refuses a total (infinite-domain) operand");
{
	cat = AnchorMap([0, 2], [0, 1]) ++ AnchorMap([0, 4], [0, 2], beatF, secF);
	assert.(cat.mapsDimensions(\beat, \sec), "++ an unframed left side takes the right side's frames");
	cat = AnchorMap([0, 2], [0, 1]) ++ AnchorMap([0, 4], [0, 2]);
	assert.((cat.fromFrame.dimension == \any) and: { cat.toFrame.dimension == \any },
		"++ two unframed sides stay \\any");
	cat = AnchorMap([0, 2], [0, 1], beatF, MapFrame(\any)) ++ AnchorMap([0, 4], [0, 2], MapFrame(\any), secF);
	assert.(cat.mapsDimensions(\beat, \sec), "++ unifies each axis on its own");
	assert.(throws.({ AnchorMap([0, 2], [0, 1], beatF, secF) ++ AnchorMap([0, 4], [0, 2], secF, beatF) }),
		"++ refuses sides whose dimensions disagree");
	cat = AnchorMap([0, 2], [0, 1]) ++ AnchorMap([0, 2], [0, 1], beatF, MapFrame(\sec, 7));
	assert.(cat.toFrame.origin.isNil, "++ a unified axis keeps the left side's origin");
	// ---- AnchorMap.bs / sb / ss / bb (framed constructors) ----
	[[\bs, \beat, \sec], [\sb, \sec, \beat], [\ss, \sec, \sec], [\bb, \beat, \beat]].do { |s|
		var m = AnchorMap.perform(s[0], [0, 2, 4], [0, 1, 3]);
		assert.(m.mapsDimensions(s[1], s[2]), "AnchorMap.% maps % -> %".format(*s));
		assertArr.(m.ys, [0, 1, 3], "AnchorMap.% keeps the anchors".format(s[0]));
	};
}.value;
{
	var m = AnchorMap.bs([0, 2], [0, 1], \error, \carry);
	assert.((m.extendBelow == \error) and: { m.extendAbove == \carry },
		"AnchorMap.bs takes the extension policies");
	assert.(AnchorMap.bs([0, 2, 4], [0, 1, 3]).q(2).mapsDimensions(\beat, \sec),
		"AnchorMap.bs(...).q(n) is a beat -> sec MapSeq");
	[[\bs, \beat, \sec], [\sb, \sec, \beat], [\ss, \sec, \sec], [\bb, \beat, \beat]].do { |s|
		var a = AffineMap.perform(s[0], 2, 1);
		assert.(a.isKindOf(AffineMap) and: { a.mapsDimensions(s[1], s[2]) },
			"AffineMap.% maps % -> %".format(*s));
		assertClose.(a.at(3), 7, "AffineMap.% keeps scale and offset".format(s[0]), 1e-12);
	};
	assert.(AffineMap.bs.at(5) == 5, "AffineMap.bs defaults to the identity line");
}.value;
// ---- .mq / .q (MapSeq sugar) ----
{
	var cell = AnchorMap([0, 2, 4], [0, 1, 3], beatF, secF);
	var m = cell.mq(3), mm;
	assert.(m.isKindOf(MapSeq) and: { m.repeats == 3 }, "map.mq(3) is a MapSeq of 3 repeats");
	assert.(m.mapsDimensions(\beat, \sec), "mq keeps the cell's frames");
	assertArr.(m.bake.ys, MapSeq(cell, 3).bake.ys, "mq == MapSeq(cell, n)");
	assertArr.(cell.q(3).bake.ys, m.bake.ys, "map.q is an alias of mq");
	assert.(cell.mq.repeats == 1, "mq defaults to 1 repeat (like .q), not inf");
	mm = [cell, AnchorMap([0, 2, 4], [0, 1, 2], beatF, secF)].mq(2);
	assert.(mm.isKindOf(MapSeq) and: { mm.cells.size == 2 } and: { mm.repeats == 2 },
		"[a, b].mq(2) is a two-cell MapSeq");
	assertClose.(mm.at(16), 10, "and it alternates the cells (3 + 2 per cycle)");
	assert.([cell, cell].q(2).isKindOf(Pattern), "an Array's .q is still Pseq");
	assert.([AnchorMap([0, 2], [0, 1]), cell].mq.mapsDimensions(\beat, \sec),
		"[a, b].mq: an unframed cell takes the framed one's dimensions");
	assert.(cell.withFrames(MapFrame(\beat), MapFrame(\sec, 5)).mq(2).toFrame.origin == 5,
		"mq keeps a Number origin where the map starts");
}.value;

// ---- bake ----
b = ms2.bake;
assert.(b.isKindOf(AnchorMap), "finite all-PL MapSeq bakes to an AnchorMap");
assert.(h[\maxErrOver].(-3, 13, { |t| (b.at(t) - ms2.at(t)).abs }, 800) < 1e-9,
	"baked MapSeq matches on a grid past both ends");
assert.(b.fromFrame == beatF and: { b.toFrame == listF }, "baked MapSeq keeps the frames");
assert.(b.xs.size == 7, "baked MapSeq dedupes the joins (% anchors)".format(b.xs.size));
assert.(MapSeq.swing(1.5).bake.isKindOf(MapSeq), "infinite MapSeq stays symbolic");
ch = ms2 >> AffineMap(2, 1, listF, wallF);
assert.(ch.bake.isKindOf(AnchorMap) and: { (ch.bake.at(5) - ch.at(5)).abs < 1e-12 },
	"a chain containing a finite MapSeq bakes to anchors");
assert.(h[\maxErrOver].(0, 10, { |t| (ch.bake.at(t) - ch.at(t)).abs }, 200) < 1e-12,
	"unbaked MapSeq chain is value-identical");

// ---- validation ----
assert.(throws.({ MapSeq([AffineMap(1, 0)]) }), "MapSeq refuses a total cell");
assert.(throws.({ MapSeq([cellA], 0) }), "MapSeq refuses repeats 0");
assert.(throws.({ MapSeq([cellA], 2.5) }), "MapSeq refuses fractional repeats");
assert.(throws.({ MapSeq([
		AnchorMap([0, 1], [0, 1], MapFrame(\beat), MapFrame(\beat)),
		AnchorMap([0, 1], [0, 1], MapFrame(\beat), MapFrame(\sec))]) }),
	"MapSeq refuses cells that disagree on a frame dimension");
assert.(MapSeq([
		AnchorMap([0, 1], [0, 1], MapFrame(\beat), MapFrame(\beat)),
		AnchorMap([0, 1], [0, 1])]).fromFrame.dimension == \beat,
	"\\any-dimension cells mix in and the MapSeq takes the stated dimension");

// ================= transforms (design doc step 4) =================
widths = { |map| map.ys.differentiate.drop(1) };
varOf = { |a| var mu = a.sum / a.size; a.collect { |v| (v - mu).squared }.sum / a.size };

// 5 spans of 1 beat, jittery seconds; mean slope 6/5 = 1.2
m5 = AnchorMap.fromSpans([1, 1, 1, 1, 1], [1, 2, 0.5, 1.5, 1],
	fromFrame: beatF, toFrame: secF);

// ---- clump ----
c = m5.clump(2);
assert.(c.xs.size == 4, "clump(2) on 5 spans keeps 4 anchors (got %)".format(c.xs.size));
assertArr.(c.xs, [0, 2, 4, 5], "clump(2) keeps the boundary xs verbatim");
assertArr.(c.ys, [0, 3, 5, 6], "clump(2) keeps the boundary ys verbatim");
assertArr.(c.domain, m5.domain, "clump preserves the input extent");
assertArr.(c.range, m5.range, "clump preserves the output extent (endpoints pinned)");
c = m5.clump([2, 1]);
assertArr.(c.xs, [0, 2, 3, 5], "clump([2,1]) cycles the group sizes");
assertArr.(c.ys, [0, 3, 3.5, 6], "clump([2,1]) ys follow the same index set");
assertArr.(m5.clump(4).xs, [0, 4, 5], "clump remainder group keeps the final anchor");
c = AnchorMap(m5.xs, m5.ys, beatF, secF, \error, \carry).clump(2);
assert.(c.fromFrame == beatF and: { c.toFrame == secF }, "clump carries the frames");
assert.(c.extendBelow == \error and: { c.extendAbove == \carry },
	"clump carries the per-end extension");
assert.(throws.({ m5.clump([2, 0]) }), "clump rejects non-positive group sizes");
// clump(every:) counts input units, not anchors
c = m5.clump(every: 2);
assertArr.(c.xs, [0, 2, 4, 5], "clump(every: 2) keeps a grid point every 2 beats plus the end");
assertArr.(c.ys, [0, 3, 5, 6], "clump(every:) ys are the map's own values there");
assertArr.(m5.clump(every: 1.5).xs, [0, 1.5, 3, 4.5, 5], "clump(every:) grid points between anchors");
assertClose.(m5.clump(every: 1.5).ys[1], m5.at(1.5), "a between-anchor grid point sits exactly on the map", 1e-12);
assertArr.(m5.clump(every: [2, 1]).xs, [0, 2, 3, 5], "clump(every:) cycles an array of steps");
assertArr.(m5.clump(every: 2.5).xs, [0, 2.5, 5], "a grid point on the end is not doubled");
assertArr.(m5.clump(every: 10).xs, [0, 5], "a step past the end keeps just the endpoints");
{
	// after an oversampling edit, every: still lands on the bars
	var g = MapSeq(AnchorMap([0, 2, 4], [0, 1.6, 2], beatF, secF), 2).easeTo(
		MapSeq(AnchorMap([0, 2, 4], [0, 0.667, 2], beatF, secF), 4), 5, 5, 1, flatten: 0);
	var cb = g.clump(every: 4);
	assert.(g.xs.size > 50, "the eased map is oversampled (% anchors)".format(g.xs.size));
	assertArr.(cb.xs, (0, 4 .. g.xs.last), "clump(every: 4) keeps one point per bar");
	assert.(cb.xs.every { |x, i| (cb.ys[i] - g.at(x)).abs < 1e-12 },
		"and each sits exactly on the eased map");
	assertClose.(cb.tempo(1, 2), 4 / (g.at(4) - g.at(0)), "straight within a bar", 1e-9);
	assert.(cb.fromFrame == beatF and: { cb.toFrame == secF }, "clump(every:) carries the frames");
}.value;
assert.(throws.({ m5.clump(every: 0) }), "clump(every:) rejects a non-positive step");
assert.(throws.({ m5.clump(every: [1, -1]) }), "and a non-positive step in an array");

// ---- curve ----
cv0 = m5.curve(0);
assert.(cv0.xs == m5.xs, "curve(0) xs are the receiver's, bit-exact");
assert.(cv0.ys == m5.ys, "curve(0) ys are the receiver's, bit-exact");
cv1 = m5.curve(1, 8);
assert.(cv1.xs.size == ((5 * 8) + 1),
	"curve(1, 8) has spans*oversample+1 anchors (got %)".format(cv1.xs.size));
assert.((0..5).every { |i| cv1.xs[i * 8] == m5.xs[i] },
	"curve preserves the original xs exactly");
assert.((0..5).every { |i| cv1.ys[i * 8] == m5.ys[i] },
	"curve preserves the original ys exactly (anchors stay locked)");
assert.(widths.(cv1).every { |v| v > 0 },
	"curve(1) is strictly monotone everywhere (Fritsch-Carlson clamp)");
assert.(h[\maxErrOver].(0, 5, { |t| (cv1.at(t) - m5.at(t)).abs }, 200) > 1e-3,
	"curve(1) actually bends away from the linear map");
cv05 = m5.curve(0.5, 8);
assert.(h[\maxErrOver].(0, 5,
	{ |t| (cv05.at(t) - ((m5.at(t) + cv1.at(t)) * 0.5)).abs }, 400) < 1e-12,
	"curve(0.5) is exactly halfway between linear and curve(1)");
ch = cv1 >> AffineMap(2, 1, secF, wallF);
assert.(ch.bake.isKindOf(AnchorMap), "a curved map bakes in a chain like any AnchorMap");
assert.(h[\maxErrOver].(0, 5, { |t| (ch.bake.at(t) - ch.at(t)).abs }, 200) < 1e-9,
	"baked curved chain is value-identical");
assert.(throws.({ m5.curve(1, 0) }), "curve rejects oversample < 1");
// cyclic: the loop point of a repeated cell carries one slope. The second cell
// is steep enough that the monotone clamp lowers one end tangent and not the other.
[
	AnchorMap.bb([0, 1, 2], [0, 1.3, 2]),
	AnchorMap.bb([0, 1, 2, 3], [0, 0.1, 2, 2.2]),
	AnchorMap.bb([0, 1, 2, 3], [0, 0.05, 1, 3])
].do { |cell|
	var n = 512, len = cell.xs.last, e = 1e-4;
	var slopes = { |m| [(m.at(len) - m.at(len - e)) / e, (m.at(len + e) - m.at(len)) / e] };
	var plain = slopes.(cell.curve(1, n).mq(inf));
	var cyc = cell.curve(1, n, cyclic: true);
	var looped = slopes.(cyc.mq(inf));
	assert.((plain[0] - plain[1]).abs > 0.05, "plain curve jumps at the loop point (got %)".format(plain));
	assert.((looped[0] - looped[1]).abs < 0.02, "cyclic curve does not (got %)".format(looped));
	assert.(cyc.ys.differentiate.drop(1).every(_ > 0), "cyclic curve stays strictly monotone");
	assertArr.(cell.xs.collect { |x| cyc.at(x) }, cell.ys, "cyclic curve keeps the anchors", 1e-12)
};
assertArr.(AnchorMap.bb([0, 2], [0, 3]).curve(cyclic: true).ys, (0 .. 32) * (3 / 32),
	"cyclic curve of a single span stays linear", 1e-12);

// ---- quantize ----
q0 = m5.quantize(0);
assert.(q0.ys == m5.ys, "quantize(0) is the identity, bit-exact");
q1 = m5.quantize(1);
assertArr.(widths.(q1), 1.2 ! 5, "quantize(1) gives every span the mean slope", 1e-12);
[0.3, 0.7, 1].do { |a|
	var q = m5.quantize(a);
	assertClose.(q.ys.last - q.ys.first, 6, "quantize(%) preserves the output extent".format(a), 1e-12);
};
[0.3, 0.7].do { |a|
	assert.(widths.(m5.quantize(a)).every { |v| v > 0 },
		"quantize(%) stays strictly monotone".format(a));
};
q1 = AnchorMap(m5.xs, m5.ys, beatF, secF, \carry, \error).quantize(0.5);
assert.(q1.fromFrame == beatF and: { q1.toFrame == secF and: { q1.extendAbove == \error } },
	"quantize carries the frames and extension");
tm = nil;
try { tm = TempoMap([1, 1, 1, 1, 1], [1, 2, 0.5, 1.5, 1]).quantize(1).durs };
assertArr.(widths.(m5.quantize(1)), tm ? [],
	"quantize(1) span widths match the old TempoMap.quantize(1).durs", 1e-9);

// ---- quantizeWindow ----
jit = AnchorMap.fromSpans(1 ! 12,
	[0.4, 0.6, 0.45, 0.65, 0.35, 0.7, 0.5, 0.55, 0.42, 0.68, 0.38, 0.62],
	fromFrame: beatF, toFrame: secF);
assert.(jit.quantizeWindow(0).ys == jit.ys, "quantizeWindow(0) is the identity, bit-exact");
qw = jit.quantizeWindow(1, 4);
assert.(varOf.(widths.(qw)) < varOf.(widths.(jit)),
	"quantizeWindow smooths: span-width variance drops (% -> %)"
		.format(varOf.(widths.(jit)).round(1e-5), varOf.(widths.(qw)).round(1e-5)));
assertClose.(qw.ys.last - qw.ys.first, jit.ys.last - jit.ys.first,
	"quantizeWindow preserves the total output extent", 1e-12);
assert.(widths.(qw).every { |v| v > 0 }, "quantizeWindow stays strictly monotone");
assert.(qw.fromFrame == beatF and: { qw.toFrame == secF }, "quantizeWindow carries the frames");
qwd = jit.quantizeWindow(1);
assertClose.(qwd.ys.last - qwd.ys.first, jit.ys.last - jit.ys.first,
	"quantizeWindow at the default window preserves the extent", 1e-12);
assertArr.(widths.(jit.quantizeWindow(1, 1000)), widths.(jit.quantize(1)),
	"a window wider than the domain reduces to the global quantize(1)", 1e-12);

// ---- detrend: drop drift, keep jitter ----
// tempo ramps 0.4 -> 0.8 s/beat (drift) under a +-10% alternating wobble (jitter)
drifty = AnchorMap.fromSpans(1 ! 16,
	16.collect { |i| (0.4 + (i * 0.4 / 15)) * ((i.even).if { 1.1 } { 0.9 }) },
	fromFrame: beatF, toFrame: secF);
jr = { |m| var w = widths.(m); w[w.size - 4..].mean / w[..3].mean };   // late/early width: 1 = no drift
dd = drifty.detrend(1, 4);
assert.(drifty.detrend(0).ys == drifty.ys, "detrend(0) is the identity, bit-exact");
assertClose.(dd.ys.last - dd.ys.first, drifty.ys.last - drifty.ys.first,
	"detrend preserves the total output extent", 1e-12);
assert.(widths.(dd).every { |v| v > 0 }, "detrend stays strictly monotone");
assert.(dd.fromFrame == beatF and: { dd.toFrame == secF }, "detrend carries the frames");
assert.((jr.(dd) - 1).abs < ((jr.(drifty) - 1).abs * 0.5),
	"detrend removes drift: late/early width % -> %".format(jr.(drifty).round(1e-3), jr.(dd).round(1e-3)));
jdd = { |m| var w = widths.(m); (w[1..] / w[..w.size - 2]).collect(_.log).abs.mean };   // neighbour wobble
assert.(jdd.(dd) > (jdd.(drifty) * 0.5),
	"detrend keeps jitter: neighbour wobble % -> %".format(jdd.(drifty).round(1e-3), jdd.(dd).round(1e-3)));
assertArr.(widths.(drifty.detrend(1, 1000)), widths.(drifty),
	"a window wider than the domain leaves the map unchanged", 1e-12);
assertArr.(widths.(drifty.detrend(1, 0.001)), widths.(drifty.quantize(1)),
	"a window narrower than a span flattens fully (== quantize(1))", 1e-12);

// ============ local editing: slices / span transforms (§12 step 1) ============
// m5: xs [0,1,2,3,4,5], ys [0,1,3,3.5,5,6]

// ---- slices ----
sl = m5.slices(2);
assert.(sl.size == 2, "slices at one boundary gives two cells (got %)".format(sl.size));
assert.(sl.every(_.isKindOf(AnchorMap)), "slices answers AnchorMaps");
assertArr.(sl[0].xs, [0, 1, 2], "cut at an existing anchor: first cell xs");
assertArr.(sl[0].ys, [0, 1, 3], "cut at an existing anchor: first cell ys");
assertArr.(sl[1].xs, [2, 3, 4, 5], "second cell starts AT the cut, in absolute coords");
assertArr.(sl[1].ys, [3, 3.5, 5, 6], "second cell ys are absolute too");
assert.(sl[0].xs.last == sl[1].xs.first, "an existing anchor cut is not duplicated");
assertArr.(sl.collect { |c| c.xs.size }.sum ! 1, [7],
	"cutting at an anchor adds no anchors (6 + the shared cut)");
sl = m5.slices([2.5]);
assertArr.(sl[0].xs, [0, 1, 2, 2.5], "a mid-span cut synthesizes an anchor");
assertClose.(sl[0].ys.last, m5.at(2.5), "synthesized cut value == at(x), exactly", 1e-15);
assertClose.(sl[0].ys.last, 3.25, "synthesized cut value is the PL lerp");
assert.((sl[1].xs.first == 2.5) and: { sl[1].ys.first == sl[0].ys.last },
	"cells meet bit-exactly at the cut");
assert.(m5.slices([1, 2.5, 4]).size == 4, "n boundaries give n+1 cells");
assert.(m5.slices([]).size == 1, "no boundaries: one cell, the whole map");
assertArr.(m5.slices([]).first.ys, m5.ys, "the no-cut cell is the map itself");
assert.(throws.({ m5.slices([2, 2]) }), "slices rejects repeated boundaries");
assert.(throws.({ m5.slices([3, 1]) }), "slices rejects descending boundaries");
assert.(throws.({ m5.slices(0) }), "slices rejects a boundary at the domain start");
assert.(throws.({ m5.slices(5) }), "slices rejects a boundary at the domain end");
assert.(throws.({ m5.slices(7) }), "slices rejects a boundary outside the domain");
assert.(throws.({ m5.slices(-1) }), "slices rejects a boundary below the domain");
assert.(throws.({ m5.slices([\two]) }), "slices rejects a non-numeric boundary");
g = AnchorMap(m5.xs, m5.ys, beatF, secF, \error, \error);
sl = g.slices([2, 4]);
assert.(sl.every { |c| (c.fromFrame == beatF) and: { c.toFrame == secF } },
	"slices carries the frames to every cell");
assert.((sl[0].extendBelow == \error) and: { sl[0].extendAbove == \carry },
	"first cell keeps extendBelow; its cut end is \\carry");
assert.((sl[1].extendBelow == \carry) and: { sl[1].extendAbove == \carry },
	"an interior cell is \\carry at both cut ends");
assert.((sl.last.extendBelow == \carry) and: { sl.last.extendAbove == \error },
	"last cell keeps extendAbove; its cut end is \\carry");

// ---- round trip: slices -> MapSeq -> bake ----
msq = MapSeq(m5.slices([1, 2.5, 4]), 1, m5.fromFrame, m5.toFrame);
assertArr.(msq.domain, m5.domain, "the reassembled MapSeq spans the same input extent");
b = msq.bake;
assert.(b.isKindOf(AnchorMap), "slices -> MapSeq bakes back to anchors");
assertArr.(b.xs, [0, 1, 2, 2.5, 3, 4, 5], "round trip keeps every anchor and every cut", 1e-12);
assertArr.(m5.xs.collect { |x| b.at(x) }, m5.ys,
	"round trip is exact at every original anchor", 1e-12);
assert.(h[\maxErrOver].(0, 5, { |t| (b.at(t) - m5.at(t)).abs }, 500) < 1e-12,
	"round trip is exact across the whole domain");

// ---- transformSpan ----
tsId = m5.transformSpan(1, 4, { |cell| cell });
assertArr.(tsId.xs, m5.xs, "identity transformSpan keeps the xs", 1e-12);
assertArr.(tsId.ys, m5.ys, "identity transformSpan keeps the ys", 1e-12);
assert.((tsId.xs == m5.xs) and: { tsId.ys == m5.ys },
	"identity transformSpan is bit-exact on an integer-anchored map");
assert.((tsId.fromFrame == beatF) and: { tsId.toFrame == secF },
	"transformSpan carries the frames");
tsId = m5.transformSpan(1.5, 3.5, { |cell| cell });
assert.(h[\maxErrOver].(0, 5, { |t| (tsId.at(t) - m5.at(t)).abs }, 400) < 1e-12,
	"identity transformSpan at non-anchor cuts is the same map (extra anchors only)");
assertArr.(m5.transformSpan(0, 5, { |c| c.quantize(1) }).ys, m5.quantize(1).ys,
	"a whole-domain transformSpan is just the transform", 1e-12);
assert.(throws.({ m5.transformSpan(4, 1, { |c| c }) }), "transformSpan needs from < to");
assert.(throws.({ m5.transformSpan(2, 2, { |c| c }) }), "transformSpan refuses an empty span");
assert.(throws.({ m5.transformSpan(-1, 3, { |c| c }) }),
	"transformSpan refuses a span starting below the domain");
assert.(throws.({ m5.transformSpan(1, 9, { |c| c }) }),
	"transformSpan refuses a span running past the domain");
assert.(throws.({ m5.transformSpan(1, 4, { |c| AnchorMap([0, 5], [0, 3]) }) }),
	"transformSpan rejects a result whose INPUT width changed");
assert.(m5.transformSpan(1, 4, { |c| AnchorMap([0, 3], [0, 9]) }).notNil,
	"transformSpan accepts a from-scratch shape of the right input width");
assert.(throws.({ m5.transformSpan(1, 4, { |c| 7 }) }),
	"transformSpan rejects a non-MonoMap result");
assert.(throws.({ m5.transformSpan(1, 4, { |c| MapSeq.swing(1.5) }) }),
	"transformSpan rejects a result that does not bake to anchors");

// ---- quantize ----
qs = m5.quantize(1, 1, 4);
assertArr.(qs.xs, m5.xs, "quantize keeps the input anchors", 1e-12);
assertArr.(widths.(qs)[1..3], (4/3) ! 3,
	"quantize(1) gives the span's spans its mean slope", 1e-12);
assertArr.([widths.(qs)[0], widths.(qs)[4]], [1, 1],
	"spans outside the quantized span keep their widths exactly", 1e-12);
assertArr.(qs.ys[4..5], m5.ys[4..5],
	"quantize preserves the span's output extent, so later anchors do not move", 1e-12);
assertClose.(qs.ys.first, 0, "quantize leaves the origin alone", 1e-12);
assertArr.(m5.quantize(0, 1, 4).ys, m5.ys, "quantize(amount 0) is the identity", 1e-12);

// ---- origin restoration on a map whose domain does not start at 0 ----
mOff = AnchorMap([16, 17, 18, 20], [40, 41, 43, 44], beatF, secF);
sp = mOff.transformSpan(17, 18, { |c| c });
assert.((sp.xs.first == 16) and: { sp.ys.first == 40 },
	"transformSpan restores the receiver's origin exactly");
assertArr.(sp.xs, mOff.xs, "off-origin identity keeps the xs", 1e-12);
assertArr.(sp.ys, mOff.ys, "off-origin identity keeps the ys", 1e-12);
sp = mOff.scaleTempo((2).reciprocal, 17, 18);
assertClose.(sp.at(16), 40, "off-origin edit keeps the first anchor put", 1e-12);
assertClose.(sp.at(17), 41, "material before the span is untouched", 1e-12);
assertClose.(sp.at(18), 45, "the span's output width (2) doubled", 1e-12);
assertClose.(sp.at(20), 46, "material after the span shifts by the delta (+2)", 1e-12);

// ---- scaleTempo ----
// span [1, 3]: output width 3.5 - 1 = 2.5
st = m5.scaleTempo((2).reciprocal, 1, 3);
assertArr.(st.xs, m5.xs, "scaleTempo never touches the input anchors", 1e-12);
assertClose.(st.ys[1], 1, "scaleTempo leaves earlier anchors alone", 1e-12);
assertClose.(st.ys[3] - st.ys[1], 5, "factor 2 doubles the span's output width", 1e-12);
assertClose.(st.ys[2] - st.ys[1], 4,
	"anchors inside keep their relative proportions (2 of 2.5 -> 4 of 5)", 1e-12);
assertClose.(st.ys.last - m5.ys.last, 2.5,
	"later material shifts by the span's original output width", 1e-12);
assertArr.(widths.(st)[3..4], widths.(m5)[3..4],
	"spans after the stretched span keep their widths exactly", 1e-12);
assertArr.(m5.scaleTempo((1).reciprocal, 1, 3).ys, m5.ys, "scaleTempo factor 1 is the identity", 1e-12);
assert.(throws.({ m5.scaleTempo((0).reciprocal, 1, 3) }), "scaleTempo rejects factor 0");
assert.(throws.({ m5.scaleTempo((-1).reciprocal, 1, 3) }), "scaleTempo rejects a negative factor");
assert.(throws.({ m5.scaleTempo((\x).reciprocal, 1, 3) }), "scaleTempo rejects a non-numeric factor");
// preserveTotal: total 6, span 2.5 -> 5, so the remaining 3.5 must become 1
pt = m5.scaleTempo((2).reciprocal, 1, 3, true);
assertClose.(pt.ys.last - pt.ys.first, m5.ys.last - m5.ys.first,
	"preserveTotal pins the total output extent", 1e-12);
assertClose.(pt.ys[3] - pt.ys[1], 5, "preserveTotal still stretches the span itself", 1e-12);
assertArr.([widths.(pt)[0], widths.(pt)[3], widths.(pt)[4]], [1, 1.5, 1] * (1 / 3.5),
	"everything outside is scaled by one common factor", 1e-12);
assert.(widths.(pt).every { |v| v > 0 }, "preserveTotal stays strictly monotone");
assert.(throws.({ m5.scaleTempo((2).reciprocal, 0, 5, true) }),
	"preserveTotal errors when the span is the whole domain");
assert.(throws.({ m5.scaleTempo((3).reciprocal, 1, 3, true) }),
	"preserveTotal errors when the stretched span would exceed the total");
assert.(m5.scaleTempo((2.3).reciprocal, 1, 3, true).notNil,
	"preserveTotal fine right up to the limit (2.5 * 2.3 < 6)");

// ---- setSlope / setTempo ----
ssl = m5.setSlope(1, 1, 3);
assertClose.((ssl.ys[3] - ssl.ys[1]) / 2, 1, "setSlope sets the mean slope exactly", 1e-12);
assertClose.((ssl.ys[2] - ssl.ys[1]) / (ssl.ys[3] - ssl.ys[1]), 2 / 2.5,
	"setSlope preserves the span's internal shape", 1e-12);
assertArr.(ssl.xs, m5.xs, "setSlope never touches the input anchors", 1e-12);
assertClose.(ssl.ys.first, 0, "setSlope leaves the origin alone", 1e-12);
assertClose.(ssl.ys.last, 6 - 0.5, "setSlope ripples the rest (2.5 s of span -> 2)", 1e-12);
assert.(throws.({ m5.setSlope(0, 1, 3) }), "setSlope rejects slope 0");
assert.(throws.({ m5.setSlope(-2, 1, 3) }), "setSlope rejects a negative slope");
assert.(throws.({ m5.setSlope(1, 3, 1) }), "setSlope validates the span too");
stm = m5.setTempo(2, 1, 3);
assertClose.(stm.ys[3] - stm.ys[1], 1, "setTempo(2 bps): 2 beats take 1 second", 1e-12);
assertClose.(m5.setTempo(2, 1, 3).ys.last, m5.setSlope(0.5, 1, 3).ys.last,
	"setTempo(bps) == setSlope(1/bps)", 1e-12);
assert.(throws.({ m5.setTempo(0, 1, 3) }), "setTempo rejects bps 0");
assert.(throws.({ AnchorMap(m5.xs, m5.ys, MapFrame(\beat), MapFrame(\beat))
		.setTempo(2, 1, 3) }),
	"setTempo refuses a beat->beat map (a groove has no tempo)");
assert.(throws.({ AnchorMap(m5.xs, m5.ys, MapFrame(\sec), MapFrame(\beat))
		.setTempo(2, 1, 3) }),
	"setTempo refuses a sec->beat map (wrong direction)");
assert.(AnchorMap(m5.xs, m5.ys, MapFrame(\beat), MapFrame(\sec))
		.setTempo(2, 1, 3).notNil,
	"setTempo accepts any beat->sec frames");

// ---- slope / tempo / bpm: bounds default to the domain ----
assertClose.(m1.slope, 1, "slope with no bounds reads the whole domain", 1e-12);
assertClose.(m1.slope(from: 2), 1.5, "a missing to: defaults to the domain end", 1e-12);
assertClose.(m1.slope(to: 2), 0.5, "a missing from: defaults to the domain start", 1e-12);
assertClose.(m1.tempo(2), 1 / 1.5, "tempo is the reciprocal slope", 1e-12);
assertClose.(m1.bpm, 60, "bpm is tempo * 60", 1e-12);
assertClose.(m5.setTempo(2, 1, 3).tempo(1, 3), 2, "tempo(a, b) inverts setTempo(x, a, b)", 1e-12);
assertClose.(aff.slope, 2, "AffineMap slope needs no bounds (constant, no domain)", 1e-12);
assert.(throws.({ m1.slope(3, 1) }), "slope still validates from < to");

// ---- MapSeq.replaceCell / collectCells ----
mcells = MapSeq([cellA, cellB], 2, beatF, listF, \error, \carry);
msq = mcells.replaceCell(1, AnchorMap([0, 2], [0, 4]));
assert.(msq.isKindOf(MapSeq) and: { (msq === mcells).not }, "replaceCell answers a NEW MapSeq");
assertArr.(msq.outWidths, [3, 4], "replaceCell installs the new cell");
assertArr.(mcells.outWidths, [3, 2], "replaceCell does not mutate the receiver");
assert.((msq.repeats == 2) and: { (msq.fromFrame == beatF) and: { msq.toFrame == listF } },
	"replaceCell keeps repeats and frames");
assert.((msq.extendBelow == \error) and: { msq.extendAbove == \carry },
	"replaceCell keeps the per-end extension");
assertClose.(msq.at(5), 7, "replaceCell changes the values (cycleOut 3 + 4)");
assertClose.(mcells.at(5), 5, "the original MapSeq still answers its old values");
assert.(throws.({ mcells.replaceCell(2, cellA) }), "replaceCell rejects an index past the end");
assert.(throws.({ mcells.replaceCell(-1, cellA) }), "replaceCell rejects a negative index");
assert.(throws.({ mcells.replaceCell(0.5, cellA) }), "replaceCell rejects a fractional index");
assert.(throws.({ mcells.replaceCell(0, AffineMap(1, 0)) }),
	"replaceCell revalidates through the constructor (total cell refused)");
g = mcells.collectCells { |c| AnchorMap(c.xs, c.ys * 2) };
assertArr.(g.outWidths, [6, 4], "collectCells maps every cell");
assertArr.(mcells.outWidths, [3, 2], "collectCells does not mutate the receiver");
assertClose.(g.at(5), 10, "collectCells changes the values");
assert.((g.repeats == 2) and: { g.fromFrame == beatF }, "collectCells keeps repeats and frames");
assertArr.(mcells.collectCells { |c, i| c }.outWidths, [3, 2],
	"collectCells with an identity func rebuilds the same tiling");
assert.(throws.({ mcells.collectCells { |c| AffineMap(1, 0) } }),
	"collectCells revalidates through the constructor");

// ---- bridge: TempoMap.asMonoMap + array warpTo dispatch (step 5a/5b) ----
g = TempoMap([1, 1, 1, 1], [1, 1, 2, 2]);
b = g.asMonoMap;
assert.(b.isKindOf(AnchorMap), "asMonoMap returns an AnchorMap");
assert.(b.mapsDimensions(\beat, \sec), "asMonoMap default frame dimensions");
assertArr.(b.warp([1, 1, 1, 1]), g.mapBeats([1, 1, 1, 1]),
	"asMonoMap agrees with mapBeats inside the domain");
assertClose.(b.at(6), 10, "bridged map carries past the end (old clamp would flatline at 6)");
g.durs = [9, 9, 9, 9];
assertArr.(b.warp([1, 1, 1, 1]), [1, 1, 2, 2],
	"asMonoMap is a snapshot — later TempoMap mutation does not leak in");
b = g.asMonoMap(fromFrame: beatF, toFrame: secF);
assert.(b.fromFrame == beatF, "asMonoMap binds given frames");
assertArr.([1, 1, 1, 1].warpTo(g.asMonoMap), g.asMonoMap.warp([1, 1, 1, 1]),
	"array warpTo dispatches MonoMap to warp");
g = TempoMap([1, 1, 1, 1], [1, 1, 2, 2]);
assertArr.([1, 1, 1].warpTo(g), g.mapBeats([1, 1, 1]),
	"array warpTo TempoMap path unchanged");
assertArr.([1, 1].warpTo(MapSeq.swing(1.5)), [1.2, 0.8],
	"warpTo works with any MonoMap (swing MapSeq)");

// ---- warpTo(target, from) ----
assertArr.([1, 1, 1, 1].warpTo(m1, 1), m1.warp([1, 1, 1, 1], 1),
	"warpTo(MonoMap, from) == map.warp(deltas, from)");
assertArr.([1, 1].warpTo(g, 1), [1, 2], "warpTo(TempoMap, from) starts at that beat");
assertArr.([1, 2, 3.5, 2, 1].warpTo({ |p| Env([0, 10], [6])[p] }, from: 0.5),
	[10/6, 20/6, 25/6, 1e-9, 1e-9], "warpTo(Function, from) == mapDeltasFrom(from, func)", 1e-9);
assertArr.([1, 1].warpTo([1, 2, 3], 1), [2, 3], "warpTo(Array, from) looks up from that position");
assertArr.([1, 1].warpTo([1, 2, 3]), [1, 2], "warpTo(Array) without from is unchanged");

// ---- FunctionMap (the fromFunction escape hatch, step 5d's substrate) ----
fm = FunctionMap({ |x| x * 3 }, { |y| y / 3 }, [0, 10], beatF, secF);
assertClose.(fm.at(2), 6, "function map forward");
assertClose.(fm.invAt(6), 2, "function map inverse");
assertArr.(fm.domain, [0, 10], "function map domain is what it declared");
assertArr.(fm.range, [0, 30], "function map range is the image of its domain");
assertClose.(fm.inverse.at(6), 2, "function map inverse.at");
assert.(fm.inverse.fromFrame == secF and: { fm.inverse.toFrame == beatF },
	"function map inverse swaps frames");
assertArr.(fm.inverse.domain, [0, 30], "function map inverse domain is the range");
assert.(fm.bake === fm, "function map does not bake (no exact finite form)");
assert.(fm.withFrames(listF, wallF).fromFrame == listF, "function map withFrames");
assert.(throws.({ FunctionMap({ |x| x }) }), "function map needs both directions");
assert.(throws.({ FunctionMap({ |x| x }, { |y| y }, [5, 1]) }),
	"function map rejects an empty domain");
// \carry means "trust the function outside the domain"; \error fences it off
assertClose.(fm.at(20), 60, "carry trusts the function above the domain");
fmT = FunctionMap({ |x| x * 3 }, { |y| y / 3 }, [0, 10], beatF, secF, \error, \error);
assert.(throws.({ fmT.at(-1) }), "\\error below refuses under the domain");
assert.(throws.({ fmT.at(11) }), "\\error above refuses over the domain");
assert.(throws.({ fmT.invAt(-1) }), "\\error below guards the OUTPUT axis on invAt");
assertClose.(fmT.at(10), 30, "the domain end itself is inside");
// sample: exact on a linear map, frames and policy carried over
fmS = fm.sample(4);
assert.(fmS.isKindOf(AnchorMap), "sample freezes to an AnchorMap");
assert.(fmS.xs.size == 5, "sample n gives n+1 anchors");
assertClose.(fmS.xs.last, 10, "sample pins the far end of the domain");
assertClose.(fmS.at(7), 21, "sample of a linear map is exact");
assert.(fmS.fromFrame == beatF and: { fmS.toFrame == secF }, "sample keeps the frames");
assert.(throws.({ fm.sample(0) }), "sample rejects n < 1");
assert.(throws.({ FunctionMap({ |x| x }, { |y| y }).sample }),
	"sample needs a finite domain");

// ---- 5c: MIDIItemTempoMap.asMonoMap ----
// anchors at 10, 11, 12, 14 s for beats 0..3 — t0 10, relative times 0,1,2,4
mit = MIDIItemTempoMap.fromAnchors([10, 11, 12, 14], [0, 1, 2, 3]);
mitM = mit.asMonoMap;
assert.(mitM.isKindOf(AnchorMap), "MIDIItemTempoMap.asMonoMap returns an AnchorMap");
assert.(mitM.mapsDimensions(\beat, \sec), "5c maps beat -> sec");
assertArr.(mitM.xs, [0, 1, 2, 3], "5c beat anchors are the cumulative beat spans");
assertArr.(mitM.ys, [0, 1, 2, 4], "5c sec anchors are the relative times");
assertArr.([0, 0.5, 1, 2, 2.5, 3].collect { |b| mitM.at(b) },
	[0, 0.5, 1, 2, 2.5, 3].collect { |b| mit.timeAt(b) },
	"5c agrees with timeAt across the domain");
assertClose.(mitM.at(4), 6, "5c carries the final tempo past the end, like timeAt");
assertClose.(mitM.at(-1), -1, "5c carries the first tempo below 0, like timeAt");
assertClose.(mitM.invAt(4), 3, "5c inverts");
// absolute origin
mitA = mit.asMonoMap(origin: \absolute);
assertArr.(mitA.ys, [10, 11, 12, 14], "origin \\absolute adds t0");
assertArr.([0, 1.5, 3].collect { |b| mitA.at(b) },
	[0, 1.5, 3].collect { |b| mit.timeAt(b) + mit.t0 },
	"origin \\absolute matches timeAt + t0 (EventList.timeAtBeat's idiom)");
assert.(mitM.toFrame.isRelative and: { mitA.toFrame.isRelative.not },
	"the seconds frame records relative vs absolute origin");
assert.(mitM.toFrame.unifies(mitA.toFrame), "but both are \\sec and still compose");
assert.(throws.({ mit.asMonoMap(origin: \wall) }), "origin must be relative or absolute");
// legacy-compatible readers and trims: an absolute AnchorMap answers what the
// old map does, so code written against MIDIItemTempoMap keeps its meaning
assertArr.(mitA.times, mit.times, "times: seconds from the first anchor, as the old map");
assertArr.(mitA.beats, mit.beats, "beats: the beat gaps, as the old map");
assertArr.(mitA.beatDomain, mit.beatDomain, "beatDomain matches the old map");
assertArr.(mitA.timeDomain, mit.timeDomain + mit.t0,
	"timeDomain is the real range: the old map's, placed at t0");
assertArr.(mitA.fromBeat(1, 3).beatDomain, [0, 2], "beatDomain of a re-zeroed slice starts at 0");
assert.(throws.({ mitA.inverse.times }), "legacy readers refuse a sec -> beat map");
lg = mitA.fromBeat(1, 3);
lgOld = mit.fromBeat(1, 3);
assertArr.(lg.xs, [0, 1, 2], "fromBeat re-zeroes the beats");
assertArr.(lg.beats, lgOld.beats, "fromBeat beats match the old fromBeat");
assertArr.(lg.times, lgOld.times, "fromBeat times match the old fromBeat");
assertClose.(lg.ys.first, lgOld.t0, "fromBeat keeps the absolute start that the old map put in t0");
assertArr.(mitA.fromBeat(2).xs, [0, 1], "fromBeat(from) runs to the end");
assertArr.(mitA.fromBeat(nil, 2).xs, [0, 1, 2], "fromBeat(nil, to) starts at the first anchor");
assertArr.(mitA.fromBeat(0.5, 2.5).xs, [0, 0.5, 1.5, 2], "fromBeat cuts between anchors");
assertArr.(mitA.fromBeat(0, 3).xs, mitA.xs, "fromBeat over the whole domain is the map itself");
assertClose.(mitA.fromBeat(2, 5).ys.last, mitA.at(5), "fromBeat past the end reads the extension");
assert.(throws.({ mitA.fromBeat(2, 2) }), "fromBeat refuses an empty span");
assertArr.(mitA.trim(1, 3).xs, lg.xs, "trim is fromBeat");
assert.(mitA.fromBeat(1, 2).quantize(1, 0, 1).notNil,
	"a span addressed in the trimmed map's own beats is inside it");
// curve: same algorithm and default oversampling as the old map
lgC = mitA.curve(1);
assertArr.(lgC.xs.collect { |b| lgC.at(b) - mitA.ys.first },
	lgC.xs.collect { |b| mit.curve(1).timeAt(b) }, "curve(1) matches the old curve at every node", 1e-6);
assert.(lgC.xs.size == ((3 * 32) + 1), "curve oversamples 32 per span by default");
// snapshot: no aliasing of the source arrays
mit.beats = [5, 5, 5];
assertArr.(mitM.ys, [0, 1, 2, 4], "5c is a snapshot — later mutation does not leak in");
// frames are dimensions: maps off one take, or off different sources, compose
mkNote = { |ts, note = 60| (midicmd: \noteOn, type: \mk, timestamp: ts,
	midinote: note, dur: 0.5, sustain: 0.5, amp: 0.5) };
fxNotes = [0, 1, 2, 3, 4, 6].collect { |ts| mkNote.(ts) };
fxPlayer = MIDIItemPlayer(fxNotes, nil);
tk1 = MIDIItemTempoMap(fxPlayer, { |n| n[0..4] }, [1, 1, 1, 1, 1]);
tk2 = MIDIItemTempoMap(fxPlayer, { |n| n[0..4] }, [2, 2, 2, 2, 2]);
assert.((tk1.asMonoMap >> tk2.asMonoMap.inverse).isKindOf(ComposedMap),
	"one take's maps compose (a beat->beat relabel)");
assert.((tk1.asMonoMap >> tk1.asMonoMap.inverse).isKindOf(ComposedMap),
	"two separate snapshots of one map compose (no per-call frame minting)");
assert.(throws.({ tk1.asMonoMap >> tk2.asMonoMap }), "beat->sec >> beat->sec still refuses");
// curved maps are refused, not silently flattened
mitC = MIDIItemTempoMap.fromAnchors([0, 1, 2, 4], [0, 1, 2, 3]).curve(1);
assert.(throws.({ mitC.asMonoMap }), "a curved map refuses to snapshot");
assertArr.(mitC.asMonoMap(allowCurved: true).ys, [0, 1, 2, 4],
	"allowCurved takes the linear anchors, explicitly dropping the curve");

// ---- §12 seam: MonoMap -> AnchorTempoMap (the REVERSE bridge) ----
// beats 0,1,2,3 played at 10, 11, 12, 14 s (the 5c fixture, the other way round)
ad = AnchorMap([0, 1, 2, 3], [10, 11, 12, 14], MapFrame(\beat), MapFrame(\sec));
atm = ad.asAnchorTempoMap;
assert.(atm.isKindOf(AnchorTempoMap), "asAnchorTempoMap returns a concrete AnchorTempoMap");
assertClose.(atm.t0, 10, "rebase: false keeps the first anchor's seconds as t0 (take-absolute)");
assertArr.(atm.times, [0, 1, 2, 4], "anchor times normalized against t0");
assertArr.(atm.beats, [1, 1, 1], "beat SPANS come from the map's beat-side anchors");
// orientation is read from the frame dimensions, so the inverse map converts identically
atmInv = ad.inverse.asAnchorTempoMap;
assert.(ad.inverse.mapsDimensions(\sec, \beat), "the inverse really is sec -> beat");
assertClose.(atmInv.t0, atm.t0, "sec->beat orientation finds the same t0");
assertArr.(atmInv.times, atm.times, "sec->beat orientation recovers the same times");
assertArr.(atmInv.beats, atm.beats, "sec->beat orientation recovers the same beats");
// rebase: the two placements, and round trips against the source map
atmR = ad.asAnchorTempoMap(rebase: true);
assertClose.(atmR.t0, 0, "rebase: true puts the first anchor at 0 s (a list clock is a shape)");
assertArr.(atmR.times, atm.times, "rebase moves the origin only, never the shape");
assertArr.([0, 0.5, 2, 3, 4].collect { |b| atm.timeAt(b) + atm.t0 },
	[0, 0.5, 2, 3, 4].collect { |b| ad.at(b) },
	"rebase false: timeAt + t0 reproduces the source map (carry past the end included)");
assertArr.([0, 0.5, 2, 3].collect { |b| atmR.timeAt(b) },
	[0, 0.5, 2, 3].collect { |b| ad.at(b) - 10 },
	"rebase true: timeAt alone reproduces the source map's shape from 0");
assertArr.([10, 11.5, 14].collect { |t| atm.beatAt(t - atm.t0) },
	[10, 11.5, 14].collect { |t| ad.invAt(t) }, "beatAt inverts the source map");
// refusals: nothing is guessed or silently approximated
assert.(throws.({ AffineMap(2, 1, beatF, secF).asAnchorTempoMap }),
	"an AffineMap is total — no finite anchors to hand over");
assert.(throws.({ AnchorMap([0, 1], [0, 2], MapFrame(\beat), MapFrame(\beat))
	.asAnchorTempoMap }), "a beat->beat map (a groove) is not a tempo map");
assert.(throws.({ AnchorMap([0, 1], [0, 2]).asAnchorTempoMap }),
	"\\any dimensions refuse to guess an orientation (withFrames binds the real axes)");
assert.(throws.({ fm.asAnchorTempoMap }),
	"a FunctionMap stays symbolic under bake and is refused (.sample(n) is the freeze)");
assert.(throws.({ (fm >> AffineMap(2, 0, secF, wallF)).asAnchorTempoMap }),
	"a chain holding a FunctionMap is refused too");
assert.(throws.({ MapSeq([AnchorMap([0, 1], [0, 1], beatF, secF)], inf,
	beatF, secF).asAnchorTempoMap }), "infinite repeats have no finite anchor table");
assertArr.(fm.sample(4).asAnchorTempoMap.times, fm.sample(4).ys - fm.sample(4).ys.first,
	"the named way out works: sample(n) then convert");

// the relative note survives transforms, inverse, composition and bake
assert.(mitM.quantize(0.5).toFrame.isRelative, "transforms keep the relative note");
assert.(mitM.inverse.fromFrame.isRelative, "inverse carries the note to the input side");
assert.((mitM.inverse >> mitM).bake.toFrame.isRelative, "bake keeps the outer frames' note");
assert.(mitM.deepCopy.toFrame.isRelative, "the note survives a deepCopy");

// ---- §12 seam: EventList.tempoMap_ holds a normalized AnchorMap ----
elT = EventList.new;
elT.tempoMap = ad;
assert.(elT.tempoMap.isKindOf(AnchorMap), "a MonoMap assigned to tempoMap is stored as an AnchorMap");
assert.((elT.tempoMap.xs.first == 0) and: { elT.tempoMap.ys.first == 0 },
	"the stored clock is normalized to beat 0, second 0");
assertClose.(elT.t0, 10, "the removed seconds offset is the list's t0");
assert.(elT.tempoMap.toFrame.isOffset and: { elT.tempoMap.toFrame.origin == 10 },
	"the stored seconds frame carries the list's t0 as its origin");
assertArr.([0, 1, 2.5, 3].collect { |b| elT.tempoMap.timeAt(b) },
	[0, 1, 2.5, 3].collect { |b| ad.at(b) - 10 },
	"the stored clock agrees with the source map's values from beat 0");
assertClose.(elT.baseWallDelta(0, 3), 4, "the stored clock drives baseWallDelta");
assert.(elT.tempoMap.asMonoMap === elT.tempoMap, "asMonoMap on the stored clock is itself");
assert.(elT.tempoMap.quantizeWindow(0.5).isKindOf(AnchorMap),
	"MonoMap methods work on the stored clock directly");
// edits, copies and snapshots keep t0
elT.quantize(0.5);
assertClose.(elT.t0, 10, "an edit method keeps t0");
assertClose.(elT.copy.t0, 10, "copy carries t0");
assertClose.(elT.prClockSnapshot.t0, 10, "the clock snapshot carries t0");
// old maps are converted, not stored by reference
tmPass = MIDIItemTempoMap.fromAnchors([5, 6, 7], [0, 1, 2]);
elT.tempoMap = tmPass;
assert.(elT.tempoMap.isKindOf(AnchorMap), "a MIDIItemTempoMap is converted to an AnchorMap");
assertClose.(elT.t0, 5, "and its t0 moves to the list");
assertArr.(elT.tempoMap.times, [0, 1, 2], "conversion preserves the relative anchor times");
assertArr.(elT.tempoMap.beats, [1, 1], "conversion preserves the beat gaps");
tmPass = MIDIItemTempoMap.fromAnchors([5, 6, 7.5, 8, 9.5], [0, 1, 2, 3, 4]).curve(1, 8);
elT.tempoMap = tmPass;
assert.(h[\maxErrOver].(-1, 6, { |b| (elT.tempoMap.timeAt(b) - tmPass.timeAt(b)).abs }, 400) < 1e-9,
	"a curved old map converts exactly, at any oversample");
assertClose.(elT.t0, 5, "the curved map's t0 moves to the list");
// refusals
assert.(throws.({ elT.tempoMap = fm }), "a FunctionMap is refused (freeze it with .sample(n))");
elT.tempoMap = AffineMap(2, 0.5, beatF, secF);
assert.(elT.tempoMap.isKindOf(AnchorMap), "an AffineMap clock is stored as anchors");
assertClose.(elT.tempoMap.timeAt(10), 20, "an AffineMap clock keeps its scale past the anchors", 1e-12);
assertClose.(elT.t0, 0.5, "an AffineMap clock's offset becomes t0", 1e-12);
elT.tempoMap = AffineMap(2, 0, beatF, beatF) >> AffineMap(0.5, 0, beatF, secF);
assertClose.(elT.tempoMap.timeAt(3), 3, "an all-affine chain is accepted as a clock", 1e-12);
assert.(throws.({ elT.tempoMap = AffineMap(2, 0, beatF, beatF) }), "a beat -> beat AffineMap is refused");
assert.(throws.({ elT.tempoMap = AnchorMap([0, 1], [0, 2], beatF, beatF) }),
	"a beat -> beat map is refused");
assert.(throws.({ elT.tempoMap = 42 }), "a non-map is refused");
elT.tempoMap = nil;
assert.(elT.tempoMap.isNil, "nil still clears the clock");
// swapping the clock invalidates the memoized beat->wall integral
elC = EventList.new;
elC.add(0, tempoTrack: 1);
elC.add(8, midinote: 60);
tEnvC = elC.tempoEnv;
elC.tempoMap = ad;
assertClose.(elC.beatToWall(3, tEnvC), 4, "beatToWall through the first coerced clock");
elC.tempoMap = AnchorMap([0, 1, 2, 3], [0, 2, 4, 8], MapFrame(\beat), MapFrame(\sec));
assertClose.(elC.beatToWall(3, tEnvC), 8,
	"assigning a new clock drops the cache keyed on the RETAINED tempoEnv");

// ---- scaleBeats ----
sb = m1.scaleBeats(0.5);
assertArr.(sb.xs, [0, 1, 2], "scaleBeats multiplies the beat axis", 1e-12);
assertArr.(sb.ys, m1.ys, "scaleBeats leaves performed times alone", 1e-12);
assertArr.(m1.xs, [0, 2, 4], "scaleBeats does not mutate the receiver", 1e-12);
assertClose.(sb.timeAt(0.5), m1.timeAt(1), "scaleBeats: timeAt(k * b) == old timeAt(b)", 1e-12);
assertClose.(sb.tempo, m1.tempo * 0.5, "scaleBeats: tempo scales by k", 1e-12);
assert.((sb.fromFrame == m1.fromFrame) and: { sb.toFrame == m1.toFrame }, "scaleBeats keeps frames");
assert.(sb.extendBelow == m1.extendBelow and: { sb.extendAbove == m1.extendAbove },
	"scaleBeats keeps the extension policy");
assert.(throws.({ m1.scaleBeats(0) }), "scaleBeats refuses k <= 0");
assert.(throws.({ AnchorMap([0, 1], [0, 2], beatF, beatF).scaleBeats(2) }),
	"scaleBeats refuses a map that is not beat -> sec");
// the case that broke: a list clock is always an AnchorMap
elS = EventList.new;
elS.tempoMap = AnchorMap([0, 2, 4], [0, 1, 4], beatF, secF);
assertClose.(elS.tempoMap.scaleBeats(0.5).scaleTempo(2).fromBeat(0, 1).timeAt(1), 0.5,
	"a list clock chains scaleBeats into scaleTempo and fromBeat", 1e-12);

/* sections run in their own closures from here on: one top-level function
   holding the whole suite overflows sclang's selector table ("Selector table
   too big"), and a command-line run then exits idle with no output. */
// ---- AffineMap.asAnchorMap, + and * on maps, Env.asAnchorMap ----
{
	ad = AffineMap(2, 1, beatF, secF).asAnchorMap(0, 4);
	assertArr.(ad.xs, [0, 4], "asAnchorMap anchors at lo and hi");
	assertArr.(ad.ys, [1, 9], "asAnchorMap reads the line at lo and hi");
	assertClose.(ad.at(-3), -5, "asAnchorMap carries the line below", 1e-12);
	assert.((ad.fromFrame == beatF) and: { ad.toFrame == secF }, "asAnchorMap keeps frames");
	assert.(throws.({ AffineMap(2, 1).asAnchorMap(1, 1) }), "asAnchorMap refuses lo >= hi");
	sp = m1 + 3;
	assert.(sp.isKindOf(AnchorMap), "AnchorMap + c stays an AnchorMap");
	assertArr.(sp.ys, [3, 4, 7], "AnchorMap + c shifts the outputs");
	assertArr.(sp.xs, m1.xs, "AnchorMap + c leaves the inputs");
	assert.((sp.toFrame == m1.toFrame) and: { sp.extendAbove == m1.extendAbove }, "+ keeps frames and policy");
	assertArr.((m1 * 2).ys, [0, 2, 8], "AnchorMap * k scales the outputs");
	assertClose.((aff + 1).at(3), 8, "AffineMap + c", 1e-12);
	assertClose.((aff * 3).at(3), 21, "AffineMap * k scales scale and offset", 1e-12);
	assert.((aff * 3).isKindOf(AffineMap), "AffineMap * k stays affine");
	assert.(throws.({ m1 * 0 }), "* refuses k <= 0");
	assert.(throws.({ m1 * -1 }), "* refuses a negative k");
	assert.(throws.({ m1 + \x }), "+ refuses a non-number");
	fmT = FunctionMap({ |x| x * x }, { |y| y.sqrt }, [0, 4], beatF, secF);
	assertClose.((fmT + 2).at(3), 11, "a FunctionMap + c chains symbolically", 1e-12);
	assertClose.((fmT * 2).invAt(18), 3, "a FunctionMap * k inverts through the chain", 1e-9);
	tEnvC = Env([0.5, 1, 3], [2, 2]).asAnchorMap(\beat, \sec);
	assertArr.(tEnvC.xs, [0, 2, 4], "Env.asAnchorMap: times become xs from 0");
	assertArr.(tEnvC.ys, [0.5, 1, 3], "Env.asAnchorMap: levels become ys");
	assert.(tEnvC.mapsDimensions(\beat, \sec), "Env.asAnchorMap takes frames");
	assertClose.(tEnvC.at(5), 4, "Env.asAnchorMap carries the end slope (Env.at would clamp)", 1e-12);
	assert.(throws.({ Env([0, 1, 2], [1, 1], \exp).asAnchorMap }), "Env.asAnchorMap refuses a curved env");
	assert.(throws.({ Env([0, 1, 1], [1, 1]).asAnchorMap }), "Env.asAnchorMap refuses a flat segment");
}.value;

// ---- ComposedMap.bake bakes its links first ----
{
	var g = AnchorMap.bb([0, 3, 4, 5], [0, 1, 4, 5]).mq(8);
	var chain = g >> AnchorMap.bs([0, 64], [0, 64]) >> AffineMap.ss(0.5);
	var baked = chain.bake;
	assert.(baked.isKindOf(AnchorMap), "a chain with a finite MapSeq link bakes to anchors");
	assert.(baked.mapsDimensions(\beat, \sec), "and keeps the chain's outer frames");
	assert.([0, 1.5, 3, 7, 12.5, 40].every { |x| (baked.at(x) - chain.at(x)).abs < 1e-12 },
		"and agrees with the symbolic chain");
	assert.((MapSeq.swing(1.5) >> AffineMap(2, 0)).bake.isKindOf(ComposedMap),
		"an infinite MapSeq link still leaves the chain symbolic");
	assert.(EventList.new.tempoMap_(chain).tempoMap.isKindOf(AnchorMap),
		"a list clock accepts the chain");
}.value;

// ---- trim on every map, and >>.trim ----
{
	var swing = MapSeq.swing(1.5, 1), fine = MapSeq.swing(1.5, 0.5);
	var tempo = AffineMap.bs(0.5, 3);
	var rubato = AnchorMap.bs([2, 6, 10], [20, 22, 25]);
	// trimmed.at(x - lo) == chain.at(x) across [lo, hi]
	var agrees = { |trimmed, chain, lo, hi|
		trimmed.isKindOf(AnchorMap)
		and: { (trimmed.xs.first == 0) and: { (trimmed.xs.last - (hi - lo)).abs < 1e-9 } }
		and: {
			(0 .. 200).every { |i|
				var x = lo + ((hi - lo) * i / 200);
				(trimmed.at(x - lo) - chain.at(x)).abs < 1e-9
			}
		}
	};
	var chain, r;

	chain = swing >> tempo;
	r = chain.trim(0, 64);
	assert.(agrees.(r, chain, 0, 64), "trim: an infinite groove over a tempo, exact");
	assert.(r.mapsDimensions(\beat, \sec), "trim keeps the chain's axes");
	assertClose.(r.ys.first, 3, "trim leaves the seconds alone");
	assert.(agrees.(chain.trim(0.3, 7.7), chain, 0.3, 7.7), "trim: mid-cycle bounds");
	assert.(agrees.(chain.trim(-3.4, 2), chain, -3.4, 2), "trim: a start below 0");
	assert.(agrees.(chain.trim(5, 5.1), chain, 5, 5.1), "trim: a span inside one piece");
	assert.(agrees.(swing.trim(1, 5), swing, 1, 5), "trim: a bare infinite MapSeq");
	assert.(agrees.(tempo.trim(2, 6), tempo, 2, 6), "trim: an AffineMap");
	chain = fine >> swing >> tempo;
	assert.(agrees.(chain.trim(0, 16), chain, 0, 16), "trim: two infinite grooves at different scales");
	assertArr.((fine >> swing).trim(0, 1).ys, [0, 0.36, 0.6, 0.84, 1], "nested swing splits 60:40 twice");
	assert.(EventList.new.tempoMap_(chain.trim(0, 16)).tempoMap.isKindOf(AnchorMap),
		"a list clock accepts a trimmed infinite chain");

	// missing bounds come from the finite links
	chain = swing >> rubato;
	r = chain.trim;
	assert.(agrees.(r, chain, 2, 10), "trim with no bounds covers the finite map");
	assertClose.(r.ys.last, 25, "and ends where the finite map ends");
	assert.(agrees.(chain.trim(4), chain, 4, 10), "trim(from) runs to the finite map's end");
	chain = swing >> rubato >> AnchorMap.ss([0, 23], [0, 30]);
	assert.(agrees.(chain.trim, chain, 2, chain.invAt(30)), "trim: the overlap of two finite maps");
	assert.(throws.({ (rubato >> AnchorMap.ss([0, 5], [0, 5])).trim }),
		"trim refuses finite maps that never overlap");
	assert.(throws.({ (swing >> tempo).trim }), "trim needs a length from somewhere");
	assert.(throws.({ (swing >> tempo).trim(nil, 8) }), "and both ends of it");
	assert.(throws.({ (swing >> tempo).trim(4, 4) }), "trim refuses an empty span");
	assert.(throws.({ (swing >> tempo).trim(0, inf) }), "trim refuses an infinite bound");

	// end policies
	r = AnchorMap.bs([2, 6, 10], [20, 22, 25], \error, \error);
	chain = swing >> r;
	assert.((chain.trim.extendBelow == \error) and: { chain.trim.extendAbove == \error },
		"trim keeps \\error on ends that were not cut");
	assert.((chain.trim(3, 9).extendBelow == \carry) and: { chain.trim(3, 9).extendAbove == \carry },
		"a cut end carries");
	assert.(agrees.(chain.trim, swing >> rubato, 2, 10), "\\error ends trim to the same map");
	assert.(throws.({ chain.trim(0, 12) }), "trim refuses to run past an \\error end");

	// functions, and MapSeqs whose cells hold an infinite groove
	assert.(throws.({
		(swing >> FunctionMap({ |x| x * 2 }, { |y| y / 2 }, nil, \beat, \sec)).trim(0, 4)
	}), "trim refuses a FunctionMap");
	chain = MapSeq([AnchorMap.bb([0, 4], [0, 4]) >> swing], inf) >> tempo;
	assert.(agrees.(chain.trim(1, 9), chain, 1, 9), "trim: cells that hold an infinite groove");
	chain = AnchorMap.bs([0, 1, 2], [0, 0.4, 1]).mq(3);
	assert.(agrees.(chain.trim, chain, 0, 6), "trim: a finite MapSeq covers its passes");

	// the input axis decides the unit, and its origin moves with the renumbering
	r = AnchorMap([0, 10, 30], [0, 11, 33], MapFrame(\sec, 12), \sec).trim(10, 30);
	assertArr.(r.xs, [0, 20], "a sec -> sec map trims on seconds");
	assert.(r.fromFrame.origin == 22, "a Number origin on the input moves by from");
	r = AnchorMap([0, 10, 30], [0, 11, 33], MapFrame(\sec, \absolute), \sec);
	assert.(r.trim(10, 30).fromFrame.origin == 10, "an \\absolute input becomes one counted from `from`");
	assert.(r.trim(0, 30).fromFrame.origin == \absolute, "and stays \\absolute when nothing moved");
	r = AnchorMap([0, 4, 8], [0, 2, 5], \beat, MapFrame(\sec, 12));
	assert.((swing >> r).trim(4, 8).secOrigin == 12, "a list clock's origin survives trim");

	assertArr.((swing >> rubato).fromBeat(2, 6).xs, (swing >> rubato).trim(2, 6).xs, "fromBeat is trim");
	r = swing >>.trim rubato;
	assertArr.(r.ys, (swing >> rubato).trim.ys, ">>.trim is (a >> b).trim");
	assert.((fine >> swing >>.trim rubato).isKindOf(AnchorMap), ">>.trim trims everything to its left");
	assert.(throws.({ swing >>.trm rubato }), ">> refuses an adverb it does not know");
}.value;

// ---- an infinite clock on an EventList ----
{
	var chain = MapSeq.swing(1.5, 0.5) >> MapSeq.swing(1.5, 1) >> AffineMap.bs(0.5, 3);
	// the same clock cut far past anything read here: the two must agree everywhere
	var pair = { |fill|
		[chain, chain.trim(0, 400)].collect { |map, i|
			var l = EventList(("infClock" ++ i).asSymbol).clear;
			l.tempoMap = map;
			fill.value(l);
			l
		}
	};
	var same = { |a, b, tol = 1e-9|
		(a.size == b.size) and: { a.notEmpty } and: {
			a.every { |x, i| (x - b[i]).abs < tol }
		}
	};
	var sched = { |l, from| l.prepare(100, from).collect { |i| i[\time] }.asArray.sort };
	var b2w = { |l| var env = l.tempoEnv; (0, 0.1 .. 200).collect { |b| l.beatToWall(b, env) } };
	var w2b = { |l| var env = l.tempoEnv; (0, 0.13 .. 90).collect { |b| l.wallToBeat(b, env) } };
	var take = { |l|
		MIDIItemPlayer(List.newFrom([0, 0.5, 1.5, 2.25].collect { |t|
			(midicmd: \noteOn, type: \mk, midinote: 60, amp: 0.5, timestamp: t, sustain: 0.2, dur: 0.2)
		}), nil)
	};
	var ls, inf_, fin, stamp, anchors, map;

	ls = pair.value { |l| (0, 0.25 .. 90).do { |b| l.add(b, foo: b) } };
	#inf_, fin = ls;
	assert.(inf_.tempoMap.isKindOf(ComposedMap) and: { inf_.tempoMap.domain.isNil },
		"an infinite clock is kept symbolic");
	assertClose.(inf_.tempoMap.at(0), 0, "and its beat 0 sits at second 0");
	assertClose.(inf_.t0, 3, "with the offset moved to t0");
	assertClose.(inf_.tempoMap.secOrigin, 3, "which rides on the clock's seconds axis");
	assert.(same.(b2w.(inf_), b2w.(fin)), "infinite clock: beatToWall");
	assert.(same.(w2b.(inf_), w2b.(fin)), "infinite clock: wallToBeat");
	assert.(same.(sched.(inf_, 0), sched.(fin, 0)), "infinite clock: the schedule from 0");
	assert.(same.(sched.(inf_, 60.3), sched.(fin, 60.3)), "infinite clock: the schedule from mid-list");
	assertClose.(inf_.beatToWall(1001) - inf_.beatToWall(1000), 0.5, "beat 1000 still runs at tempo", 1e-9);
	assertClose.(inf_.beatToWall(1000.5) - inf_.beatToWall(1000), 0.3, "and still swings", 1e-9);
	inf_.tempoMap = inf_.tempoMap;
	assertClose.(inf_.t0, 3, "reassigning a list's own clock changes nothing");
	assertClose.(inf_.copy.beatToWall(77.3), fin.beatToWall(77.3), "copy carries the infinite clock", 1e-9);
	assertClose.(inf_.prClockSnapshot.t0, 3, "the clock snapshot keeps t0");
	assertClose.(inf_.prClockSnapshot.beatToWall(77.3), fin.beatToWall(77.3),
		"and answers the same clock", 1e-9);

	ls = pair.value { |l|
		(0, 0.25 .. 40).do { |b| l.add(b, foo: b) };
		l.add(0, tempoTrack: 1);
		l.add(4, tempoTrack: Tuple3(1.5, 4, \lin));
		l.add(20, tempoTrack: 0.8)
	};
	assert.(same.(b2w.(ls[0]), b2w.(ls[1])), "infinite clock under \\tempoTrack: beatToWall");
	assert.(same.(w2b.(ls[0]), w2b.(ls[1]), 1e-6), "infinite clock under \\tempoTrack: wallToBeat");
	assert.(same.(sched.(ls[0], 6.1), sched.(ls[1], 6.1)), "infinite clock under \\tempoTrack: schedule");

	ls = pair.value { |l|
		var parent = EventList((l.name.asString ++ "Parent").asSymbol).clear;
		(0, 0.25 .. 20).do { |b| l.add(b, foo: b) };
		parent.tempoMap = l.tempoMap;
		parent.add(2, type: \eventList, eventList: l, align: 0.4);
		parent.add(30, type: \eventList, eventList: l, followTrack: true);
		parent.add(60, type: \mi2, player: take.(l), followTrack: \list);
		parent
	};
	assert.(same.(sched.(ls[0], 0), sched.(ls[1], 0)), "infinite clocks nest, align and carry \\mi2");

	// edits need anchors
	assert.(throws.({ inf_.quantize(0.5) }), "an edit on an infinite clock is refused");
	assert.(inf_.tempoMap.isKindOf(ComposedMap), "and leaves the clock alone");
	inf_.tempoMap = inf_.tempoMap.trim(0, 16);
	assertClose.(inf_.t0, 3, "a list's own clock keeps its t0 through trim");
	inf_.quantize(1);
	assertClose.(inf_.beatToWall(0.25), 0.125, "trimmed, it can be edited");

	// a groove over a finite rubato, and what stays refused
	fin.tempoMap = MapSeq.swing(1.5, 1) >> AnchorMap.bs([0, 8, 16], [0, 4, 9]);
	assertClose.(fin.beatToWall(100.5) - fin.beatToWall(100), 0.6 * 5 / 8,
		"past a finite rubato the groove goes on at its last tempo", 1e-9);
	fin.tempoMap = AnchorMap.bs([0, 1, 2], [0, 0.4, 1]).mq(inf);
	assertClose.(fin.beatToWall(201), 100.4, "a bare infinite MapSeq is a clock");
	assert.(throws.({
		fin.tempoMap = MapSeq.swing(1.5) >> FunctionMap({ |x| x * 2 }, { |y| y / 2 }, nil, \beat, \sec)
	}), "a FunctionMap inside an infinite chain is refused");
	assert.(throws.({ fin.tempoMap = MapSeq.swing(1.5) }), "a beat -> beat groove alone is refused");

	// a take recorded against it: sampled for a given length, then on at its tempo
	ls = pair.value { |l| l.add(0, tempoTrack: 1); l.add(4, tempoTrack: Tuple3(1.2, 2, \lin)) };
	stamp = (list: ls[0].prClockSnapshot, tempoEnv: ls[0].tempoEnv, when: 5.3);
	anchors = TakeArchive.prStampPairs(stamp, 230);
	map = AnchorMap(anchors[1], anchors[0], \beat, \sec);
	assert.((8, 8.1 .. 380).every { |b|
		(map.at(b) - (ls[1].beatToWall(b, ls[1].tempoEnv) - ls[1].beatToWall(5.3, ls[1].tempoEnv))).abs < 1e-6
	}, "stamp pairs follow the infinite clock");
	assertClose.(map.at(3001) - map.at(3000), 0.6, "and past the end keep its tempo", 1e-3);

	// as data, through a file
	{
		var path = PathName.tmp +/+ "monomap-data-test.txt";
		var maps = [
			chain, AffineMap.bs(1/3, 0.1), AnchorMap.bs([0, 1/3, 2], [0.1, 2/7, 3], \error, \carry),
			AnchorMap([0, 1], [0, 1], \beat, MapFrame(\sec, 12.5)),
			AnchorMap([0, 1], [0, 1], \beat, MapFrame(\sec, \absolute)),
			MapSeq([AnchorMap.bs([0, 1], [0, 0.4]), AnchorMap.bs([0, 1], [0, 0.6])], 3)
		];
		var back;
		maps.collect(_.asData).writeArchive(path);
		back = Object.readArchive(path).collect { |d| MonoMap.fromData(d) };
		File.delete(path);
		maps.do { |m, i|
			var b = back[i];
			assert.((b.class == m.class) and: { b.fromFrame == m.fromFrame } and: { b.toFrame == m.toFrame }
				and: { b.extendBelow == m.extendBelow } and: { b.extendAbove == m.extendAbove }
				and: { (0, 0.05 .. 9).every { |x| (b.at(x) - m.at(x)).abs < 1e-12 } },
				"asData round-trips % through a file".format(m.class))
		};
		assert.(throws.({ (MapSeq.swing(1.5) >> FunctionMap({ |x| x }, { |y| y })).asData }),
			"a FunctionMap cannot be written as data")
	}.value;
}.value;

(h[\report].() == 0).if { 0.exit } { 1.exit };
)
