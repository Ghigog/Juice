package com.juice.ui.liquid

import android.animation.ArgbEvaluator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import android.view.View
import androidx.annotation.ColorInt
import com.juice.core.liquid.Froth
import com.juice.core.liquid.LiquidEngine
import com.juice.core.liquid.LiquidFrame
import com.juice.core.liquid.LiquidFrames
import com.juice.core.liquid.LiquidPacer
import com.juice.core.liquid.LiquidQuality
import com.juice.core.liquid.LiquidSim
import com.juice.core.liquid.ScreenGravity
import com.juice.core.liquid.Spray
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Thirst Reservoir: the juice in the centre card, a particle fluid ([LiquidEngine]) shaded by an AGSL
 * shader. [fill] (the Thirst Meter) sets how much juice there is; it reads the accelerometer while visible,
 * froths when shaken, sloshes on [kick], [touchDown] and friends, and stops its frame loop entirely once
 * the juice has settled. What an [erupt]ion throws out of the card is drawn by [drawSpray], over everything else. Needs a hardware-accelerated window; on a software canvas it draws plain dots.
 *
 * The engine lives on [runner]'s thread: everything that touches it is posted there, and each step is
 * handed to the UI as a [LiquidFrame], so physics never holds up a UI frame. [quality] trades particle size
 * and shading resolution for speed.
 *
 * Touches come from the card's Compose pointer input, not from this View, so drawing gestures keep working.
 */
class JuiceLiquidView internal constructor(
    context: Context,
    private val random: Random,
    private val runner: LiquidRunner,
) : View(context), SensorEventListener {

    constructor(context: Context) : this(context, Random.Default, LiquidRunner.shared)

    /** Fill level, 0 (thirsty) to 1 (satiated, the card full). New juice streams in; drained juice leaves from the surface. */
    var fill = 0f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (v == field) return
            field = v
            onEngine { it.fillTo(v); applySparkle(it, v); startLoop() }
        }

    /** Particle size and shading resolution. Set on every recomposition, so a no-op unless it changes. */
    var quality = LiquidQuality.BALANCED
        set(value) {
            if (value == field) return
            field = value
            val f = fill
            onEngine { it.setQuality(value, f); publish(it) }
            layoutField(); shaderDirty = true; invalidate()
        }

    /** Corner radius of the glass card, in dp. */
    var glassCornerDp = 30f
        set(value) { field = value; onEngine { it.sim.p.corner = value - 4f }; updateClip(); shaderDirty = true; invalidate() }

    /** Golden Honey: thicker juice that settles faster. */
    var viscous = false
        set(value) { field = value; onEngine { applyViscosity(it, value) } }

    /** Carbonated flavours grow bubbles when shaken; still ones only foam. */
    var fizz = true
        set(value) { field = value; onEngine { it.froth.carbonated = value } }

    /** Reduce motion turns this off: no tilt, shake or touch, the juice rests on the bottom. Set on every recomposition, so a no-op unless it changes. */
    var sloshEnabled = true
        set(value) { if (value == field) return; field = value; onEngine { it.motion = value; startLoop() } }

    /** Foam, bubbles and pops. */
    var particlesEnabled = true
        set(value) { if (value == field) return; field = value; onEngine { it.frothEnabled = value; publish(it) } }

    private val density = resources.displayMetrics.density

    /** Only touched on [runner]'s thread. */
    internal var engine: LiquidEngine? = null
        private set
    private val frames = LiquidFrames()
    /** What [onDraw] last drew; [drawSpray] draws the same one, so the two always meet at the rim. */
    private var drawn: LiquidFrame? = null

    private var accent = Color.parseColor("#FFB020")
    private var deep = Color.parseColor("#E8590C")
    private val cream = Color.parseColor("#FFF8EC")

    // ---------- rendering resources ----------
    /**
     * The particle field. The blobs overlap a dozen deep but are soft, so they are painted at [FIELD_DETAIL] of the
     * shading's resolution: an eighth of the pixels, for the same picture.
     */
    private val fieldNode = RenderNode("juice-field").apply { setUseCompositingLayer(true, null) }
    /** The field scaled up to the quality's field scale and shaded there by the AGSL effect. */
    private val shadeNode = RenderNode("juice-shade")
    /** A layer the size of [shadeNode], so the shader runs at that resolution before it is scaled up to the card. */
    private val liquidNode = RenderNode("juice-liquid")

    private val sprayFieldNode = RenderNode("juice-spray-field")
    private val sprayNode = RenderNode("juice-spray").apply { setUseCompositingLayer(true, null) }

    /** Null when the AGSL fails to compile; [onDraw] then draws plain dots. */
    private val shader: RuntimeShader? = compile()
    private val sprayShader: RuntimeShader? by lazy(LazyThreadSafetyMode.NONE) { compile() }

    private fun compile(): RuntimeShader? = try {
        RuntimeShader(LiquidShaders.COMPOSITE)
    } catch (e: RuntimeException) {
        Log.e(TAG, "Liquid shader failed to compile; drawing plain dots", e)
        null
    }
    private var shaderDirty = true
    private val kernel = kernelBitmap()
    /** Every particle in one draw: white falloff texture, tinted per vertex (R juice, B foam), added up. */
    private val stamp = Paint().apply {
        blendMode = BlendMode.PLUS; isFilterBitmap = true
        shader = BitmapShader(kernel, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }
    private val cells = Paint().apply { isFilterBitmap = true }
    private val sprite = Paint().apply { isFilterBitmap = true }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f }
    private val speck = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleBmp = bubbleBitmap()
    private var cellBmp = foamCellBitmap().also { cells.shader = BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    private val rect = RectF()
    private val clip = Path()

    private val stampBatch = QuadBatch(LiquidSim.CAPACITY + Spray.CAPACITY, KERNEL_PX.toFloat())
    private val cellBatch = QuadBatch(CELLS, CELL_PX.toFloat())

    // three foam cells per particle and per drop of spray, with fixed offsets and sizes
    private val cellOx = FloatArray(CELLS)
    private val cellOy = FloatArray(CELLS)
    private val cellSize = FloatArray(CELLS)

    init {
        val r = Random(7)
        for (i in cellOx.indices) {
            cellOx[i] = (r.nextFloat() - 0.5f) * 14f; cellOy[i] = (r.nextFloat() - 0.5f) * 14f
            val h = r.nextFloat(); cellSize[i] = 4f + h * h * 11f
        }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Runs [block] with the engine on its thread, once there is one. */
    private fun onEngine(block: (LiquidEngine) -> Unit) = runner.post { engine?.let(block) }

    /** On the engine's thread: hands the engine's state to the UI and asks for a draw. */
    private fun publish(e: LiquidEngine) { frames.publish(e); postInvalidateOnAnimation() }

    /** Sets the drink colours (ARGB). Accent is the main juice colour, deep is the darker tone in thick areas. */
    fun setFlavour(@ColorInt accentColor: Int, @ColorInt deepColor: Int) {
        if (accentColor == accent && deepColor == deep) return
        accent = accentColor; deep = deepColor
        cellBmp = foamCellBitmap()
        cells.shader = BitmapShader(cellBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shaderDirty = true
        invalidate()
    }

    private var blendFrom: Pair<Int, Int>? = null
    private var blendTarget: Pair<Int, Int> = accent to deep
    private var blendStartNanos = -1L
    private var blendNanos = 0L
    private val argb = ArgbEvaluator()
    private val blendCallback = Choreographer.FrameCallback { blendFrame(it) }

    /** The juice colour as drawn right now, mid-blend included. */
    internal val currentFlavour get() = accent to deep

    /**
     * Blends the drink colours to the new ones over [millis], a step per frame, like a different drink being poured.
     * The foam cell bitmap is rebuilt once, at the end. With [sloshEnabled] off (reduce motion) the colours are set at once.
     */
    fun blendTo(@ColorInt accentColor: Int, @ColorInt deepColor: Int, millis: Long = BLEND_MS) {
        Choreographer.getInstance().removeFrameCallback(blendCallback)
        blendFrom = null
        if (!sloshEnabled || millis <= 0L) { setFlavour(accentColor, deepColor); return }
        if (accentColor == accent && deepColor == deep) return
        blendFrom = accent to deep
        blendTarget = accentColor to deepColor
        blendStartNanos = -1L
        blendNanos = millis * 1_000_000L
        Choreographer.getInstance().postFrameCallback(blendCallback)
    }

    /** One blend step at frame time [now] (ns); the first frame after [blendTo] starts the clock. */
    internal fun blendFrame(now: Long) {
        val from = blendFrom ?: return
        if (blendStartNanos < 0L) blendStartNanos = now
        val t = ((now - blendStartNanos).toFloat() / blendNanos).coerceIn(0f, 1f)
        if (t >= 1f) {
            blendFrom = null
            setFlavour(blendTarget.first, blendTarget.second)
            return
        }
        accent = argb.evaluate(t, from.first, blendTarget.first) as Int
        deep = argb.evaluate(t, from.second, blendTarget.second) as Int
        shaderDirty = true
        invalidate()
        Choreographer.getInstance().postFrameCallback(blendCallback)
    }

    /** Sloshes the juice sideways, e.g. on a carousel snap (signed by direction) or a completion. */
    fun kick(velocity: Float) = onEngine { it.kick(velocity); startLoop() }

    /** A burst of froth: [count] is how big, about 40 for reaching Satiated and 10 for a completion. */
    fun emitParticles(count: Int = 40) = onEngine { it.splash(count * SPLASH_PER_PARTICLE); startLoop() }

    /** How hard the phone is being shaken, 0 to 3, as of the last step; 0 while the juice rests. Any thread may read it. */
    @Volatile var shake = 0f
        private set

    /** Whether an eruption is under way or its spray is still in the air, as of the last step. Any thread may read it. */
    @Volatile var erupting = false
        private set

    /** The geyser's burst: shoots all the juice out of the top of the card; the host draws what leaves it with [drawSpray]. */
    fun erupt() = onEngine { it.erupt(ERUPT_STRENGTH); startLoop() }

    /** A finger on the card at ([x], [y]), both 0..1 across the view. */
    fun touchDown(x: Float, y: Float) {
        val tx = x * width / density; val ty = y * height / density
        onEngine { it.touchDown(tx, ty); startLoop() }
    }
    fun touchMove(x: Float, y: Float) {
        val tx = x * width / density; val ty = y * height / density
        onEngine { it.touchMove(tx, ty) }
    }
    fun touchUp() = onEngine { it.touchUp() }

    private fun applySparkle(e: LiquidEngine, fill: Float) { e.froth.sparkle = if (fill > SATIATED_FILL) SATIATED_SPARKLE else 0f }

    private fun applyViscosity(e: LiquidEngine, viscous: Boolean) {
        e.sim.p.xsph = if (viscous) HONEY_XSPH else WATER_XSPH
        e.sim.p.damp = if (viscous) HONEY_DAMP else WATER_DAMP
    }

    // ---------- size ----------
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w <= 0 || h <= 0) return
        val wd = w / density; val hd = h / density
        val corner = glassCornerDp; val motion = sloshEnabled; val froth = particlesEnabled; val carbonated = fizz
        val thick = viscous; val q = quality; val f = fill
        runner.post {
            val e = engine
            if (e == null) {
                val created = LiquidEngine(wd, hd, random).apply {
                    sim.p.corner = corner - 4f
                    sim.setRadius(q.h)
                    fingerRadius = max(26f, wd * 0.09f)
                    this.motion = motion
                    frothEnabled = froth
                    this.froth.carbonated = carbonated
                }
                applyViscosity(created, thick)
                applySparkle(created, f)
                engine = created
                // The first pour is already resting, so opening the overlay never shows the glass filling up.
                created.fill(f)
                publish(created)
            } else { e.resize(wd, hd, f); publish(e) }
            startLoop()
        }
        layoutField()
        updateClip()
        shaderDirty = true
    }

    private fun fieldScale() = quality.fieldScale

    private fun layoutField() {
        if (width <= 0 || height <= 0) return
        val fw = ceil(width * fieldScale()).toInt(); val fh = ceil(height * fieldScale()).toInt()
        fieldNode.setPosition(0, 0, ceil(fw * FIELD_DETAIL).toInt(), ceil(fh * FIELD_DETAIL).toInt())
        shadeNode.setPosition(0, 0, fw, fh)
        liquidNode.setPosition(0, 0, fw, fh)
        // At full resolution there is nothing to scale up, so skip the extra layer.
        liquidNode.setUseCompositingLayer(fieldScale() < 1f, null)
    }

    private fun updateClip() {
        clip.reset()
        clip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), glassCornerDp * density, glassCornerDp * density, Path.Direction.CW)
    }

    // ---------- frame loop (fixed 60 Hz sim on the engine's thread, stops when asleep) ----------
    @Volatile private var running = false
    private val pacer = LiquidPacer()
    private val stats = LiquidStats()
    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            val e = engine ?: run { running = false; return }
            if (!running) return
            val steps = pacer.steps(now)
            var changed = false
            val t0 = System.nanoTime()
            repeat(steps) { changed = e.tick() or changed }
            val took = System.nanoTime() - t0
            pacer.took(steps, took)
            if (steps > 0) stats.stepped(steps, took, e.sim.count)
            erupting = e.erupting
            if (changed) publish(e)
            shake = if (e.sleeping) 0f else e.froth.shake
            when {
                e.sleeping -> running = false
                pacer.behind -> runner.postFrameNow(this)
                else -> runner.postFrame(this)
            }
        }
    }

    /** Whether the frame loop is posted; it stops once the juice settles. */
    internal val animating get() = running

    /** On the engine's thread. */
    private fun startLoop() {
        val e = engine ?: return
        if (running || !active) return
        e.wake()
        running = true; pacer.reset()
        runner.postFrame(frame)
    }

    /** On the engine's thread. */
    private fun stopLoop() { runner.removeFrame(frame); running = false; shake = 0f }

    // ---------- visibility: sensors and loop only run while shown ----------
    /** Only touched on the engine's thread. */
    private var active = false
    private var shown = false
    private val sensors = context.getSystemService(SensorManager::class.java)

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        setShown(isVisible)
    }

    override fun onDetachedFromWindow() {
        setShown(false)
        super.onDetachedFromWindow()
    }

    private fun setShown(on: Boolean) {
        if (on == shown) return
        shown = on
        if (on) {
            sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, runner.handler)
            }
        } else sensors?.unregisterListener(this)
        runner.post {
            active = on
            if (on) startLoop() else { haveMotion = false; stopLoop() }
        }
    }

    // ---------- accelerometer (delivered on the engine's thread) ----------
    private var smGx = 0f; private var smGy = 1f; private var haveMotion = false

    override fun onSensorChanged(event: SensorEvent) {
        onAcceleration(event.values[0], event.values[1], event.values[2])
    }

    /** An accelerometer reading in m/s², device axes. On the engine's thread. */
    internal fun onAcceleration(ax: Float, ay: Float, az: Float) {
        val e = engine ?: return
        val quarterTurns = when (display?.rotation) {
            Surface.ROTATION_90 -> 1; Surface.ROTATION_180 -> 2; Surface.ROTATION_270 -> 3; else -> 0
        }
        val g = ScreenGravity.of(ax, ay, az, quarterTurns)
        if (haveMotion) { smGx = smGx * 0.35f + g.x * 0.65f; smGy = smGy * 0.35f + g.y * 0.65f }
        else { smGx = g.x; smGy = g.y; haveMotion = true }
        e.setGravity(smGx, smGy, g.z)
        if (!running && (e.wantsToWake() || !e.sleeping)) startLoop()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // ---------- drawing (UI thread, from the newest frame) ----------
    override fun onDraw(canvas: Canvas) {
        val f = frames.latest()
        drawn = f
        val composite = shader
        if (composite == null || !canvas.isHardwareAccelerated) { drawFallback(canvas, f); return }
        val t0 = System.nanoTime()
        val fs = fieldScale()
        val scale = density * fs

        // 1. every particle into the field in one draw (additive: R juice, B foam)
        stampParticles(f, Float.MAX_VALUE)
        val rc = fieldNode.beginRecording()
        rc.scale(scale * FIELD_DETAIL, scale * FIELD_DETAIL)
        stampBatch.draw(rc, stamp)
        fieldNode.endRecording()
        val sc = shadeNode.beginRecording()
        sc.scale(1f / FIELD_DETAIL, 1f / FIELD_DETAIL)
        sc.drawRenderNode(fieldNode)
        shadeNode.endRecording()

        // 2. threshold and shade with AGSL, at the quality's field scale
        if (shaderDirty || f.loose != shadedLoose || f.shimmer != shadedShimmer || f.downX != shadedDownX || f.downY != shadedDownY) {
            shade(composite, shadeNode, scale, f)
            shadedLoose = f.loose; shadedShimmer = f.shimmer; shadedDownX = f.downX; shadedDownY = f.downY
            shaderDirty = false
        }
        val lc = liquidNode.beginRecording()
        lc.drawRenderNode(shadeNode)
        liquidNode.endRecording()

        canvas.save()
        canvas.clipPath(clip)
        canvas.save()
        canvas.scale(1f / fs, 1f / fs)
        canvas.drawRenderNode(liquidNode)
        canvas.restore()

        canvas.scale(density, density)
        if (f.froth) drawFroth(canvas, f)
        canvas.restore()
        stats.drew(System.nanoTime() - t0, quality)
    }

    private var shadedLoose = 0f; private var shadedShimmer = 0f
    private var shadedDownX = 0f; private var shadedDownY = 0f

    private fun shade(composite: RuntimeShader, node: RenderNode, scale: Float, f: LiquidFrame) {
        composite.setFloatUniform("size", node.width.toFloat(), node.height.toFloat())
        composite.setFloatUniform("px", scale)
        composite.setFloatUniform("corner", glassCornerDp)
        composite.setFloatUniform("loose", f.loose)
        composite.setFloatUniform("down", f.downX, f.downY)
        composite.setFloatUniform("shimmer", f.shimmer)
        setColor(composite, "acc", accent); setColor(composite, "deep", deep); setColor(composite, "cream", cream)
        node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(composite, "field"))
    }

    /** Stamps the juice above [below] (dp from the card's top) and every drop of spray into the field's batch. */
    private fun stampParticles(f: LiquidFrame, below: Float) {
        stampBatch.clear()
        for (i in 0 until f.count) {
            if (f.y[i] > below) continue
            val foam = f.foam[i]; val juice = 1f - foam
            // Juice packed together stamps wide and faint, so its surface is smooth; a lone drop small and strong, so it stays a drop.
            val packed = smooth(0f, 1f, f.packed[i])
            val rad = f.h * (LONE_STAMP + (PACKED_STAMP - LONE_STAMP) * packed)
            val weight = LONE_WEIGHT + (PACKED_WEIGHT - LONE_WEIGHT) * packed
            val r = (weight * juice * 255f).roundToInt()
            val b = (weight * FOAM_WEIGHT * foam * 255f).roundToInt()
            stampBatch.add(f.x[i], f.y[i], rad, Color.rgb(r, 0, b))
        }
        for (i in 0 until f.drops) {
            val foam = f.dropFoam[i]; val juice = 1f - foam
            val color = Color.rgb((DROP_WEIGHT * juice * 255f).roundToInt(), 0, (DROP_WEIGHT * FOAM_WEIGHT * foam * 255f).roundToInt())
            stampBatch.add(f.dropX[i], f.dropY[i], f.dropR[i] * DROP_KERNEL, color)
        }
    }

    /**
     * Draws what an eruption has thrown out of the card, on a canvas with its origin at this view's top-left
     * corner and room to draw over the whole window. Inside the card's outline [onDraw] shows the spray, behind the
     * text. Both fields hold the juice and the spray around the rim, so the liquid runs across it without a seam.
     */
    fun drawSpray(canvas: Canvas) {
        val f = drawn ?: return
        if (f.drops == 0) return
        canvas.save()
        canvas.clipOutPath(clip)
        val composite = sprayShader
        val root = rootView
        if (composite == null || !canvas.isHardwareAccelerated || root.width == 0 || root.height == 0) {
            speck.color = withAlpha(accent, 0.9f)
            for (i in 0 until f.drops) canvas.drawCircle(f.dropX[i] * density, f.dropY[i] * density, f.dropR[i] * density, speck)
            canvas.restore()
            return
        }
        getLocationInWindow(origin)
        val left = origin[0].toFloat(); val top = origin[1].toFloat()
        val fw = ceil(root.width * SPRAY_SCALE).toInt(); val fh = ceil(root.height * SPRAY_SCALE).toInt()
        val scale = density * SPRAY_SCALE
        sprayFieldNode.setPosition(0, 0, fw, fh)
        sprayNode.setPosition(0, 0, fw, fh)
        stampParticles(f, RIM_DP)
        val rc = sprayFieldNode.beginRecording()
        rc.scale(scale, scale)
        rc.translate(left / density, top / density)
        stampBatch.draw(rc, stamp)
        sprayFieldNode.endRecording()
        shade(composite, sprayFieldNode, scale, f)
        val lc = sprayNode.beginRecording()
        lc.drawRenderNode(sprayFieldNode)
        sprayNode.endRecording()

        canvas.save()
        canvas.translate(-left, -top)
        canvas.scale(1f / SPRAY_SCALE, 1f / SPRAY_SCALE)
        canvas.drawRenderNode(sprayNode)
        canvas.restore()
        canvas.scale(density, density)
        if (f.froth) drawCells(canvas, f, RIM_DP)
        canvas.restore()
    }

    private val origin = IntArray(2)

    /** Foam cells riding on the foam above [below] and on the spray, in one draw. */
    private fun drawCells(canvas: Canvas, f: LiquidFrame, below: Float) {
        cellBatch.clear()
        for (i in 0 until f.count) if (f.y[i] <= below) addCells(i, f.x[i], f.y[i], f.foam[i], 1f)
        for (i in 0 until f.drops) addCells(LiquidSim.CAPACITY + i, f.dropX[i], f.dropY[i], f.dropFoam[i], f.dropR[i] / CELL_DROP_DP)
        cellBatch.draw(canvas, cells)
    }

    private fun addCells(i: Int, x: Float, y: Float, foam: Float, size: Float) {
        if (foam < 0.12f) return
        val a = (smooth(0.12f, 0.5f, foam) * 255f).roundToInt()
        val grow = (0.55f + 0.45f * foam) * size
        for (k in 0 until 3) {
            val c = i * 3 + k
            cellBatch.add(x + cellOx[c] * size, y + cellOy[c] * size, cellSize[c] * grow * 0.5f, Color.argb(a, 255, 255, 255))
        }
    }

    private fun drawFroth(canvas: Canvas, f: LiquidFrame) {
        // 3. foam cells riding on foam particles
        drawCells(canvas, f, Float.MAX_VALUE)
        // 4. rising bubbles
        sprite.alpha = 255
        for (k in 0 until f.bubbles) {
            val age = f.bubbleAge[k]; val st = f.bubbleStretch[k]
            val r = f.bubbleR[k] * min(1f, age / 8f) * (1f + sin(age * 0.5f + f.bubblePh[k]) * 0.06f)
            val deg = Math.toDegrees(f.bubbleAng[k].toDouble()).toFloat()
            canvas.save()
            canvas.translate(f.bubbleX[k], f.bubbleY[k]); canvas.rotate(deg); canvas.scale(1f + st, 1f - st * 0.6f); canvas.rotate(-deg)
            rect.set(-r, -r, r, r); canvas.drawBitmap(bubbleBmp, null, rect, sprite)
            canvas.restore()
        }
        // 5. pops: an expanding ring and a little spray
        for (k in 0 until f.pops) {
            val t = f.popT[k] / Froth.POP_FRAMES; val ease = 1 - (1 - t) * (1 - t); val pr = f.popR[k]
            ring.color = withAlpha(cream, (1 - t) * 0.85f)
            canvas.drawCircle(f.popX[k], f.popY[k], pr * (1 + ease * 1.8f), ring)
            if (pr > 2f) {
                speck.color = withAlpha(Color.WHITE, (1 - t) * 0.8f)
                for (s in 0 until 4) {
                    val a = f.popDir[k] + s * 1.57f; val dd = pr * (1.2f + ease * 2.6f)
                    canvas.drawCircle(f.popX[k] + cos(a) * dd, f.popY[k] + sin(a) * dd, 0.65f, speck)
                }
            }
        }
    }

    private fun drawFallback(canvas: Canvas, f: LiquidFrame) {
        speck.color = withAlpha(accent, 0.9f)
        for (i in 0 until f.count) canvas.drawCircle(f.x[i] * density, f.y[i] * density, FALLBACK_DOT_DP * density, speck)
    }

    private fun setColor(s: RuntimeShader, name: String, c: Int) =
        s.setFloatUniform(name, Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)

    // ---------- sprites, generated once ----------
    /** Soft falloff (1 - d^2)^2 in white; each particle's vertex colour tints it. */
    private fun kernelBitmap(): Bitmap {
        val n = KERNEL_PX; val px = IntArray(n * n)
        for (j in 0 until n) for (i in 0 until n) {
            val u = (i + 0.5f) / n * 2 - 1; val v = (j + 0.5f) / n * 2 - 1
            val dd = u * u + v * v
            val w = if (dd >= 1f) 0f else (1 - dd) * (1 - dd)
            px[j * n + i] = Color.argb((w * 255f).roundToInt(), 255, 255, 255)
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    private fun bubbleBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(32f, 32f, 31f,
            intArrayOf(Color.argb(0, 255, 255, 255), Color.argb(10, 255, 255, 255), Color.argb(36, 255, 255, 255),
                Color.argb(191, 255, 248, 236), Color.argb(0, 255, 248, 236)),
            floatArrayOf(0f, 0.26f, 0.78f, 0.93f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(32f, 32f, 31f, p)
        p.shader = null
        p.color = Color.argb(242, 255, 255, 255)
        c.save(); c.rotate(-40f, 22f, 21f); c.drawOval(15f, 16.5f, 29f, 25.5f, p); c.restore()
        p.color = Color.argb(128, 255, 255, 255); c.drawCircle(42f, 44f, 2.5f, p)
        return bmp
    }

    /** A soap-bubble cell: cream body, tinted rim, bright highlight. */
    private fun foamCellBitmap(): Bitmap {
        val n = CELL_PX; val px = IntArray(n * n)
        val cr = Color.red(cream) / 255f; val cg = Color.green(cream) / 255f; val cb = Color.blue(cream) / 255f
        val ar = Color.red(accent) / 255f; val ag = Color.green(accent) / 255f; val ab = Color.blue(accent) / 255f
        val dr = Color.red(deep) / 255f; val dg = Color.green(deep) / 255f; val db = Color.blue(deep) / 255f
        for (j in 0 until n) for (i in 0 until n) {
            val u = (i + 0.5f) / n * 2 - 1; val v = (j + 0.5f) / n * 2 - 1
            val d = sqrt(u * u + v * v)
            if (d > 1f) { px[j * n + i] = 0; continue }
            val edge = smooth(0.62f, 0.92f, d) * (1 - smooth(0.92f, 1f, d))
            val hi = 1 - smooth(0f, 0.38f, hypot(u + 0.34f, v + 0.36f))
            val lo = (1 - smooth(0f, 0.3f, hypot(u - 0.38f, v - 0.42f))) * 0.5f
            fun ch(c: Float, a: Float, dk: Float): Float {
                val rim = c + (dk - c) * 0.35f
                val tint = c + (a - c) * 0.4f
                return min(1f, c * 0.96f * (1 - edge) + rim * edge + hi * 0.5f + tint * lo * 0.3f)
            }
            val alpha = min(1f, 0.5f + edge * 0.45f + hi * 0.4f)
            px[j * n + i] = Color.argb((alpha * 255).roundToInt(), (ch(cr, ar, dr) * 255).roundToInt(),
                (ch(cg, ag, dg) * 255).roundToInt(), (ch(cb, ab, db) * 255).roundToInt())
        }
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }

    private fun smooth(a: Float, b: Float, x: Float): Float { val t = ((x - a) / (b - a)).coerceIn(0f, 1f); return t * t * (3 - 2 * t) }
    private fun withAlpha(c: Int, a: Float) = Color.argb((a.coerceIn(0f, 1f) * 255).roundToInt(), Color.red(c), Color.green(c), Color.blue(c))

    private companion object {
        const val TAG = "JuiceLiquidView"
        const val BLEND_MS = 400L
        /** Stamp radius of a drop on its own and of juice packed together, as shares of the sim's interaction radius. */
        const val LONE_STAMP = 0.36f
        const val PACKED_STAMP = 0.88f
        /** How strongly each stamps the field, and foam compared with juice. */
        const val LONE_WEIGHT = 0.8f
        const val PACKED_WEIGHT = 0.17f
        const val FOAM_WEIGHT = 1.1f
        const val DROP_WEIGHT = 0.675f
        const val KERNEL_PX = 64
        const val CELL_PX = 48
        /** Three foam cells for each particle in the card and each drop of spray. */
        const val CELLS = (LiquidSim.CAPACITY + Spray.CAPACITY) * 3
        /** The particle field's resolution, as a share of the shading's. */
        const val FIELD_DETAIL = 0.35f
        /** The spray covers the whole window, so it is shaded at a lower resolution than the card. */
        const val SPRAY_SCALE = 0.4f
        /** Juice this close to the rim (dp from the card's top) counts for the spray's field too. */
        const val RIM_DP = 45f
        /** A drop's stamp, as a multiple of its radius: the field's threshold cuts it back to about that radius. */
        const val DROP_KERNEL = 2.1f
        /** The drop radius at which its foam cells are as big as those in the card. */
        const val CELL_DROP_DP = 11f
        const val FALLBACK_DOT_DP = 6f
        const val SATIATED_FILL = 0.75f
        /** Chance per frame of a bubble rising on its own while Satiated. */
        const val SATIATED_SPARKLE = 0.25f
        const val SPLASH_PER_PARTICLE = 0.04f
        /** dp per frame the geyser's burst throws the juice up. */
        const val ERUPT_STRENGTH = 7f
        const val WATER_XSPH = 0.02f
        const val WATER_DAMP = 0.003f
        const val HONEY_XSPH = 0.22f
        const val HONEY_DAMP = 0.012f
    }
}
