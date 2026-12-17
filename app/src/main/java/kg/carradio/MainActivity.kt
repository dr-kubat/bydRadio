package kg.carradio

import android.Manifest
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import com.google.common.util.concurrent.ListenableFuture
import kotlin.concurrent.thread

/** Номер редакции соглашения (assets/terms.txt). Увеличьте, чтобы показать его всем заново. */
private const val TERMS_VERSION = 1

class MainActivity : AppCompatActivity() {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private lateinit var stations: MutableList<Station>
    private var snowView: SnowView? = null
    private lateinit var adapter: StationAdapter
    // Сетки, «+» и «⋮» нет в вертикальном режиме — поэтому они могут быть null
    private var grid: RecyclerView? = null
    private lateinit var logoPager: ViewPager2
    private val logoAdapter = LogoPagerAdapter()
    private var gridLastW = 0
    private var gridLastH = 0
    private lateinit var bitrateBadge: TextView
    private lateinit var stationName: TextView
    private lateinit var trackTitle: TextView
    private lateinit var statusText: TextView
    private var emptyHint: TextView? = null
    private lateinit var btnPlay: MaterialButton

    /** «Подпись» плейлиста, который сейчас загружен в плеер. */
    private var syncedSignature: String? = null

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importFromUri(it) } }
    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri -> uri?.let { exportToUri(it) } }
    private val catalogLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            if (r.data?.getBooleanExtra(CatalogActivity.EXTRA_MANUAL, false) == true) showEditDialog(null)
        }
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = updateUi()
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        Themes.apply(this)
        super.onCreate(savedInstanceState)
        stations = StationStore.load(this)
        adapter = StationAdapter(
            onClick = { playStation(it) },
            onLongClick = { showStationMenu(it) },
            onAdd = { openCatalog() }
        )
        setupViews()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        handleIncomingIntent(intent)
        if (savedInstanceState == null) checkForUpdate(silent = true)
        // Чистая установка: язык и страны, затем соглашение. Обновление: ничего не меняется.
        if (StationStore.needsOnboarding(this)) {
            if (StationStore.languageChosen(this)) showCountryPicker(first = true) else showLanguagePicker(first = true)
        } else {
            maybeShowTerms()
        }
    }

    private fun maybeShowTerms() {
        if (getSharedPreferences("carradio", MODE_PRIVATE).getInt("terms_ok", 0) < TERMS_VERSION) {
            showTerms(mandatory = true)
        }
    }

    /** Выбор языка. При первом запуске название окна на всех языках; после выбора экран перезапускается. */
    private fun showLanguagePicker(first: Boolean) {
        val cur = Locales.current(this)
        val names = Locales.LANGS.map { it.second }.toTypedArray()
        val b = AlertDialog.Builder(this)
            .setTitle("Язык · Тил · Тіл · Til")
            .setSingleChoiceItems(names, Locales.LANGS.indexOfFirst { it.first == cur }) { d, which ->
                d.dismiss()
                val code = Locales.LANGS[which].first
                if (first) StationStore.markLanguageChosen(this)
                if (code == cur) {
                    if (first) showCountryPicker(first = true)
                } else {
                    Locales.set(this, code) // перезапускает экран; onCreate продолжит с выбора стран
                }
            }
        if (first) b.setCancelable(false)
        b.show()
    }

    /** Выбор стран: самые популярные станции выбранных стран добавляются в основной список. */
    private fun showCountryPicker(first: Boolean) {
        val labels = arrayOf(
            "🇷🇺  " + getString(R.string.country_ru),
            "🇰🇬  " + getString(R.string.country_kg),
            "🇺🇿  " + getString(R.string.country_uz),
            "🇰🇿  " + getString(R.string.country_kz)
        )
        val codes = listOf("ru", "kg", "uz", "kz")
        val checked = BooleanArray(codes.size) { false }
        val b = AlertDialog.Builder(this)
            .setTitle(R.string.onboard_country_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(R.string.onboard_done) { _, _ ->
                val chosen = codes.filterIndexed { i, _ -> checked[i] }
                val n = StationStore.applyPacks(this, chosen)
                if (first) StationStore.finishOnboarding(this)
                stations = StationStore.load(this)
                adapter.submit(visible())
                applyGridLayout()
                updateEmpty()
                syncPlaylist()
                updateUi()
                if (!first) toast(getString(R.string.added_n, n))
                if (first) maybeShowTerms()
            }
        if (first) {
            b.setCancelable(false)
            b.setNeutralButton(R.string.onboard_skip) { _, _ ->
                StationStore.applyPacks(this, emptyList())
                StationStore.finishOnboarding(this)
                updateEmpty()
                maybeShowTerms()
            }
        } else {
            b.setNegativeButton(R.string.cancel, null)
        }
        b.show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        setupViews() // перестроить разметку под новую ориентацию
        updateUi()
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            val c = try { future.get() } catch (_: Exception) { return@addListener }
            controller = c
            c.addListener(playerListener)
            onControllerReady(c)
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onResume() {
        super.onResume()
        // Станции могли добавить или убрать в каталоге
        val fresh = StationStore.load(this)
        if (fresh != stations) {
            stations = fresh
            adapter.submit(visible())
            applyGridLayout()
            updateEmpty()
            syncPlaylist()
            updateUi()
        }
    }

    private fun openCatalog() = catalogLauncher.launch(Intent(this, CatalogActivity::class.java))

    override fun onStop() {
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        controllerFuture = null
        super.onStop()
    }

    // ---------------------------------------------------------------- views

    private fun setupViews() {
        setContentView(R.layout.activity_main)
        // Новогодний снегопад поверх всего экрана (нажатия проходят сквозь него)
        snowView = SnowView(this).also { it.visibility = if (StationStore.snow(this)) View.VISIBLE else View.GONE }
        findViewById<android.view.ViewGroup>(android.R.id.content).addView(
            snowView,
            android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        )
        grid = findViewById(R.id.grid)
        stationName = findViewById(R.id.stationName)
        logoPager = findViewById(R.id.logoPager)
        setupPager()
        bitrateBadge = findViewById(R.id.bitrateBadge)
        bitrateBadge.setOnClickListener {
            val id = controller?.currentMediaItem?.mediaId
            stations.find { it.id == id }?.let { showQualityPicker(it) }
        }
        trackTitle = findViewById(R.id.trackTitle)
        statusText = findViewById(R.id.statusText)
        btnPlay = findViewById(R.id.btnPlay)
        trackTitle.isSelected = true // бегущая строка

        grid?.let {
            it.layoutManager = GridLayoutManager(this, spanCount())
            it.adapter = adapter
            it.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.width != gridLastW || v.height != gridLastH) {
                    gridLastW = v.width
                    gridLastH = v.height
                    applyGridLayout()
                }
            }
        }
        adapter.submit(visible())
        applyGridLayout()
        applyButtonSize()

        findViewById<View>(R.id.btnPrev).setOnClickListener { skip(next = false) }
        findViewById<View>(R.id.btnNext).setOnClickListener { skip(next = true) }
        btnPlay.setOnClickListener { togglePlay() }
        findViewById<View?>(R.id.btnMenu)?.setOnClickListener { showMainMenu() }
        // Вертикальный режим: нажатие на логотип — список станций, долгое нажатие — меню
        findViewById<View?>(R.id.nowPlaying)?.let { area ->
            if (grid == null) {
                area.setOnClickListener { showStationPicker() }
                area.setOnLongClickListener { showMainMenu(); true }
            }
        }
        updateEmpty()
    }

    /** Станции, по которым работают плитки, карусель, кнопки «вперёд/назад» и руль. */
    private fun visible(): List<Station> {
        if (!StationStore.favMode(this)) return stations
        val f = stations.filter { it.fav }
        return if (f.isEmpty()) stations else f
    }

    private fun favTilesActive() = StationStore.favMode(this) && stations.any { it.fav }

    private fun setupPager() {
        logoPager.adapter = logoAdapter
        logoPager.offscreenPageLimit = 2
        val rv = logoPager.getChildAt(0) as RecyclerView
        rv.clipToPadding = false
        rv.clipChildren = false
        rv.overScrollMode = View.OVER_SCROLL_NEVER
        (logoPager.parent as? ViewGroup)?.clipChildren = false
        // Карусель «по кругу»: играющая станция крупно спереди; при листании предыдущая уходит
        // в сторону назад, становится меньше и бледнее и исчезает, а следующая выплывает сзади.
        // В покое видна только играющая станция.
        val dens = resources.displayMetrics.density
        logoPager.setPageTransformer { page, pos ->
            val a = kotlin.math.abs(pos).coerceAtMost(1f)
            val ease = 1f - (1f - a) * (1f - a) // быстрее уменьшаем в начале движения
            page.cameraDistance = 12000f * dens
            page.scaleX = 1f - 0.45f * ease
            page.scaleY = 1f - 0.45f * ease
            page.alpha = (1f - a) * (1f - a)
            page.rotationY = -pos.coerceIn(-1f, 1f) * 35f
            page.translationX = -pos.coerceIn(-1f, 1f) * page.width * 0.40f
            page.translationZ = (1f - a) * 8f * dens
        }
        // Небольшие поля по бокам: соседние станции появляются при листании
        logoPager.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val pad = ((r - l) * 0.12f).toInt()
            if (rv.paddingLeft != pad) rv.setPadding(pad, 0, pad, 0)
        }
        logoPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                val st = visible().getOrNull(position) ?: return
                if (st.id != controller?.currentMediaItem?.mediaId) playStation(st)
            }
        })
        // Вертикальный режим: нажатие на логотип — список станций, долгое нажатие — меню
        logoAdapter.onClick = { if (grid == null) showStationPicker() }
        logoAdapter.onLongClick = { showMainMenu() }
    }

    /** Сетка плиток: для «избранных» размер подбирается так, чтобы N плиток заполнили экран без прокрутки. */
    private fun applyGridLayout() {
        val g = grid ?: return
        val lm = g.layoutManager as? GridLayoutManager ?: return
        adapter.setShowAdd(!favTilesActive())
        if (!favTilesActive() || g.width == 0 || g.height == 0) {
            lm.spanCount = spanCount()
            adapter.setItemHeight(0)
            return
        }
        val dp = resources.displayMetrics.density
        val n = StationStore.favCount(this)
        val (cols, rows) = when (n) {
            6 -> 3 to 2
            9 -> 3 to 3
            12 -> 4 to 3
            else -> {
                val c = maxOf(1, Math.round(kotlin.math.sqrt(n * (g.width / dp) / (g.height / dp)))).coerceAtMost(n)
                c to kotlin.math.ceil(n / c.toFloat()).toInt()
            }
        }
        lm.spanCount = cols
        adapter.setItemHeight(g.height / rows - (10 * dp).toInt())
    }

    /** Размер кнопок: крупные (как в разметке), средние или мелкие. */
    private fun applyButtonSize() {
        val scale = when (StationStore.btnSize(this)) { 0 -> 1f; 1 -> 0.8f; else -> 0.62f }
        if (scale == 1f) return
        val prev = findViewById<MaterialButton>(R.id.btnPrev)
        val next = findViewById<MaterialButton>(R.id.btnNext)
        val row = prev.parent as View
        row.layoutParams = row.layoutParams.apply { height = (height * scale).toInt() }
        listOf(prev, btnPlay, next).forEach { it.iconSize = (it.iconSize * scale).toInt() }
    }

    /** Применить смену режима плиток / размеров. */
    private fun applyViewMode() {
        setupViews()
        adapter.submit(visible())
        syncPlaylist()
        updateUi()
    }

    private fun spanCount(): Int {
        val cfg = resources.configuration
        val landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
        val gridWidthDp = if (landscape) cfg.screenWidthDp * 0.57f else cfg.screenWidthDp.toFloat()
        return maxOf(2, (gridWidthDp / 165f).toInt())
    }

    private fun updateEmpty() {
        emptyHint?.visibility = if (stations.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateUi() {
        val c = controller
        val currentId = c?.currentMediaItem?.mediaId
        val station = stations.find { it.id == currentId }
        stationName.text = station?.name ?: getString(R.string.no_station)
        val logo = station?.logo ?: ""
        // Обложка трека (если включена в настройках) вместо логотипа станции
        val cover = if (StationStore.covers(this)) {
            controller?.mediaMetadata?.artworkUri?.toString()?.takeIf { it.isNotBlank() && it != logo }
        } else null
        if (station != null && station.bitrate > 0) {
            bitrateBadge.text = getString(R.string.quality_kbps, station.bitrate)
            bitrateBadge.visibility = View.VISIBLE
        } else {
            bitrateBadge.visibility = View.GONE
        }
        val vis = visible()
        logoAdapter.submit(vis)
        logoAdapter.setCover(station?.id, cover)
        val idx = vis.indexOfFirst { it.id == currentId }
        if (idx >= 0 && logoPager.currentItem != idx && logoPager.scrollState == ViewPager2.SCROLL_STATE_IDLE) {
            logoPager.setCurrentItem(idx, logoPager.isLaidOut)
        }

        // Название песни из потока (ICY-метаданные), если станция его передаёт
        val md = c?.mediaMetadata
        val live = listOfNotNull(md?.artist?.toString(), md?.title?.toString())
            .filter { it.isNotBlank() && it != station?.name && it != getString(R.string.live_air) }
            .joinToString(" — ")
        trackTitle.text = live

        statusText.text = when {
            c == null -> ""
            c.playerError != null -> getString(R.string.status_reconnect)
            c.playbackState == Player.STATE_BUFFERING -> getString(R.string.status_buffering)
            c.isPlaying -> getString(R.string.status_playing)
            station != null -> getString(R.string.status_paused)
            else -> ""
        }
        val playing = c?.playWhenReady == true
        btnPlay.setIconResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        adapter.setCurrent(currentId)
    }

    /** Список станций (для вертикального режима, где нет сетки). */
    private fun showStationPicker() {
        val vis = visible()
        if (vis.isEmpty()) {
            showMainMenu()
            return
        }
        val currentId = controller?.currentMediaItem?.mediaId
        val checked = vis.indexOfFirst { it.id == currentId }
        AlertDialog.Builder(this)
            .setSingleChoiceItems(vis.map { it.name }.toTypedArray(), checked) { d, which ->
                playStation(vis[which])
                d.dismiss()
            }
            .setNeutralButton(R.string.menu) { _, _ -> showMainMenu() }
            .show()
    }

    // ---------------------------------------------------------------- playback

    private fun signature() = visible().joinToString("\n") { "${it.id}|${it.url}|${it.name}|${it.logo}" }

    private fun buildItems(): List<MediaItem> = visible().map { s ->
        MediaItem.Builder()
            .setMediaId(s.id)
            .setUri(s.url)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(s.url)).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    // Название станции — НЕ в title: плеер ставит title из описания
                    // поверх названия песни из эфира, и песня бы затиралась
                    .setAlbumTitle(s.name)
                    .setArtworkUri(if (s.logo.isNotBlank()) Uri.parse(s.logo) else null)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .build()
            )
            .build()
    }

    private fun onControllerReady(c: MediaController) {
        val ids = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }
        if (ids.isNotEmpty() && ids == visible().map { it.id }) {
            // Сервис уже играет наш список (приложение просто открыли снова)
            syncedSignature = signature()
        } else if (visible().isNotEmpty()) {
            val lastIdx = visible().indexOfFirst { it.id == StationStore.lastId(this) }.coerceAtLeast(0)
            loadPlaylist(c, lastIdx)
            if (StationStore.autoplay(this)) c.play()
        }
        updateUi()
    }

    private fun loadPlaylist(c: MediaController, index: Int) {
        c.setMediaItems(buildItems(), index, C.TIME_UNSET)
        c.prepare()
        syncedSignature = signature()
    }

    /** Вызывается после любых правок списка станций. */
    private fun syncPlaylist() {
        val c = controller ?: return
        if (signature() == syncedSignature) return
        if (visible().isEmpty()) {
            c.stop()
            c.clearMediaItems()
            syncedSignature = signature()
            return
        }
        val curId = c.currentMediaItem?.mediaId
        val wasPlaying = c.playWhenReady
        val idx = visible().indexOfFirst { it.id == curId }
        loadPlaylist(c, idx.coerceAtLeast(0))
        if (wasPlaying && idx >= 0) c.play()
    }

    private fun playStation(s: Station) {
        val c = controller ?: return
        val idx = visible().indexOf(s)
        if (idx < 0) return
        if (signature() != syncedSignature) {
            loadPlaylist(c, idx)
        } else if (c.currentMediaItemIndex != idx || c.playbackState == Player.STATE_IDLE) {
            c.seekToDefaultPosition(idx)
        }
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
        StationStore.setLastId(this, s.id)
    }

    private fun togglePlay() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) {
            visible().firstOrNull()?.let { playStation(it) }
            return
        }
        if (c.playWhenReady) {
            c.pause()
        } else {
            // Живой эфир: после паузы начинаем с «сейчас», а не с буфера
            c.seekToDefaultPosition()
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    private fun skip(next: Boolean) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return
        if (next) c.seekToNextMediaItem() else c.seekToPreviousMediaItem()
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    // ---------------------------------------------------------------- editing

    private fun refresh() {
        StationStore.save(this, stations)
        adapter.submit(visible())
        applyGridLayout()
        updateEmpty()
        syncPlaylist()
        updateUi()
    }

    private fun bigEdit(hint: String, value: String, uri: Boolean = false, multiline: Boolean = false) =
        EditText(this).apply {
            this.hint = hint
            setText(value)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            inputType = when {
                multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                uri -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
            if (multiline) {
                minLines = 5
                maxLines = 10
                gravity = Gravity.TOP or Gravity.START
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            }
        }

    private fun dialogBox(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val pad = (20 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad / 2, pad, 0)
        views.forEach { addView(it) }
    }

    /** Добавление (station == null) или изменение станции. */
    private fun showEditDialog(station: Station?, presetUrl: String = "") {
        val nameEdit = bigEdit(getString(R.string.hint_name), station?.name ?: "")
        val urlEdit = bigEdit(getString(R.string.hint_url), station?.url ?: presetUrl, uri = true)
        val logoEdit = bigEdit(getString(R.string.hint_logo), station?.logo ?: "", uri = true)
        AlertDialog.Builder(this)
            .setTitle(if (station == null) R.string.add_station else R.string.edit_station)
            .setView(dialogBox(nameEdit, urlEdit, logoEdit))
            .setPositiveButton(R.string.save) { _, _ ->
                val url = urlEdit.text.toString().trim()
                val name = nameEdit.text.toString().trim()
                val logo = logoEdit.text.toString().trim()
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                    toast(getString(R.string.bad_url))
                    return@setPositiveButton
                }
                toast(getString(R.string.checking))
                thread {
                    val resolved = StreamResolver.resolve(url)
                    runOnUiThread {
                        val finalName = name.ifEmpty { Playlists.hostName(url) }
                        if (station == null) {
                            stations += Station(StationStore.newId(), finalName, resolved, logo)
                        } else {
                            station.name = finalName
                            station.url = resolved
                            station.logo = logo
                            if (station.streams.none { it.url == resolved }) station.streams.clear()
                        }
                        refresh()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Выбор потока станции по битрейту (если у станции их несколько). */
    private fun showQualityPicker(s: Station) {
        val opts = s.streams.sortedByDescending { it.bitrate }
        if (opts.size < 2) {
            toast(getString(R.string.quality_single))
            return
        }
        val labels = opts.map {
            if (it.bitrate > 0) getString(R.string.quality_kbps, it.bitrate) else Playlists.hostName(it.url)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.quality_title, s.name))
            .setSingleChoiceItems(labels, opts.indexOfFirst { it.url == s.url }) { d, which ->
                d.dismiss()
                if (opts[which].url != s.url) {
                    s.url = opts[which].url
                    refresh() // если станция играла — воспроизведение продолжится на новом потоке
                }
            }
            .show()
    }

    private fun showStationMenu(s: Station) {
        val i = stations.indexOf(s)
        val quality = if (s.bitrate > 0) getString(R.string.quality_current, s.bitrate) else getString(R.string.menu_quality)
        val actions = listOf<Pair<String, () -> Unit>>(
            getString(if (s.fav) R.string.fav_remove else R.string.fav_add) to {
                s.fav = !s.fav
                refresh()
            },
            quality to { showQualityPicker(s) },
            getString(R.string.edit) to { showEditDialog(s) },
            getString(R.string.move_up) to { if (i > 0) { stations.add(i - 1, stations.removeAt(i)); refresh() } },
            getString(R.string.move_down) to { if (i in 0 until stations.size - 1) { stations.add(i + 1, stations.removeAt(i)); refresh() } },
            getString(R.string.delete) to {
                AlertDialog.Builder(this)
                    .setMessage(getString(R.string.confirm_delete, s.name))
                    .setPositiveButton(R.string.delete) { _, _ -> stations.remove(s); StationStore.addDeleted(this, s); refresh() }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
                Unit
            }
        )
        AlertDialog.Builder(this)
            .setTitle(s.name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    /** Меню «Настройки». */
    private fun showMainMenu() {
        val autoplay = StationStore.autoplay(this)
        val covers = StationStore.covers(this)
        val actions = listOf<Pair<String, () -> Unit>>(
            getString(R.string.add_station) to { openCatalog() },
            getString(R.string.menu_paste) to { showPasteDialog() },
            getString(R.string.menu_import) to { importLauncher.launch(arrayOf("*/*")) },
            getString(R.string.menu_export) to { exportLauncher.launch("stations.m3u") },
            getString(if (autoplay) R.string.menu_autoplay_on else R.string.menu_autoplay_off) to {
                StationStore.setAutoplay(this, !autoplay)
                toast(getString(if (!autoplay) R.string.menu_autoplay_on else R.string.menu_autoplay_off))
            },
            getString(if (StationStore.favMode(this)) R.string.menu_tiles_fav else R.string.menu_tiles_all) to {
                val on = !StationStore.favMode(this)
                if (on && stations.none { it.fav }) toast(getString(R.string.fav_none))
                StationStore.setFavMode(this, on)
                applyViewMode()
            },
            getString(R.string.menu_fav_count, StationStore.favCount(this)) to { showFavCountPicker() },
            getString(R.string.menu_btn_size, btnSizeName(StationStore.btnSize(this))) to { showBtnSizePicker() },
            getString(if (covers) R.string.menu_covers_on else R.string.menu_covers_off) to {
                if (covers) {
                    StationStore.setCovers(this, false)
                    toast(getString(R.string.menu_covers_off))
                    updateUi()
                } else {
                    AlertDialog.Builder(this)
                        .setMessage(R.string.covers_warning)
                        .setPositiveButton(R.string.covers_enable) { _, _ ->
                            StationStore.setCovers(this, true)
                            toast(getString(R.string.menu_covers_on))
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            },
            getString(R.string.menu_language) to { showLanguagePicker(first = false) },
            getString(R.string.menu_packs) to { showCountryPicker(first = false) },
            getString(if (StationStore.snow(this)) R.string.menu_snow_on else R.string.menu_snow_off) to {
                val v = !StationStore.snow(this)
                StationStore.setSnow(this, v)
                snowView?.visibility = if (v) View.VISIBLE else View.GONE
                toast(getString(if (v) R.string.menu_snow_on else R.string.menu_snow_off))
            },
            getString(R.string.menu_theme) to { showThemePicker() },
            getString(R.string.menu_update, BuildConfig.VERSION_NAME) to { checkForUpdate(silent = false) },
            getString(R.string.menu_clear) to {
                AlertDialog.Builder(this)
                    .setMessage(R.string.confirm_clear)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        stations.forEach { StationStore.addDeleted(this, it) }
                        stations.clear()
                        refresh()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
                Unit
            },
            getString(R.string.menu_terms) to { showTerms(mandatory = false) },
            getString(R.string.menu_about) to { showAbout() }
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.settings)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    private fun btnSizeName(v: Int) = getString(when (v) { 0 -> R.string.btn_large; 1 -> R.string.btn_medium; else -> R.string.btn_small })

    private fun showBtnSizePicker() {
        val names = (0..2).map { btnSizeName(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.btn_size_title)
            .setSingleChoiceItems(names, StationStore.btnSize(this)) { d, which ->
                d.dismiss()
                StationStore.setBtnSize(this, which)
                applyViewMode()
            }
            .show()
    }

    private fun showFavCountPicker() {
        val presets = listOf(6, 9, 12)
        val cur = StationStore.favCount(this)
        val labels = presets.map { it.toString() } + getString(R.string.fav_custom)
        AlertDialog.Builder(this)
            .setTitle(R.string.fav_count_title)
            .setSingleChoiceItems(labels.toTypedArray(), presets.indexOf(cur).let { if (it < 0) presets.size else it }) { d, which ->
                d.dismiss()
                if (which < presets.size) {
                    StationStore.setFavCount(this, presets[which])
                    applyViewMode()
                } else {
                    val edit = bigEdit(getString(R.string.fav_custom_hint), cur.toString()).apply {
                        inputType = InputType.TYPE_CLASS_NUMBER
                    }
                    AlertDialog.Builder(this)
                        .setTitle(R.string.fav_count_title)
                        .setView(dialogBox(edit))
                        .setPositiveButton(R.string.save) { _, _ ->
                            edit.text.toString().toIntOrNull()?.let {
                                StationStore.setFavCount(this, it)
                                applyViewMode()
                            }
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
            .show()
    }

    private fun showThemePicker() {
        val current = Themes.ALL.indexOfFirst { it.key == Themes.currentKey(this) }
        AlertDialog.Builder(this)
            .setTitle(R.string.menu_theme)
            .setSingleChoiceItems(Themes.ALL.map { it.title }.toTypedArray(), current) { d, which ->
                d.dismiss()
                if (which != current) {
                    Themes.setKey(this, Themes.ALL[which].key)
                    recreate() // музыка не прерывается: она играет в фоновом сервисе
                }
            }
            .show()
    }

    /** Лицензионное соглашение (assets/terms.txt). При первом запуске нужно принять. */
    private fun showTerms(mandatory: Boolean) {
        val text = try {
            assets.open("terms.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            "https://github.com/dr-kubat/bydRadio/blob/main/TERMS.md"
        }
        val b = AlertDialog.Builder(this)
            .setTitle(R.string.menu_terms)
            .setMessage(text)
        if (mandatory) {
            b.setCancelable(false)
                .setPositiveButton(R.string.terms_accept) { _, _ ->
                    getSharedPreferences("carradio", MODE_PRIVATE).edit().putInt("terms_ok", TERMS_VERSION).apply()
                }
                .setNegativeButton(R.string.terms_decline) { _, _ -> finishAndRemoveTask() }
        } else {
            b.setPositiveButton(android.R.string.ok, null)
        }
        b.show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle(R.string.app_name)
            .setMessage(getString(R.string.about_text, BuildConfig.VERSION_NAME))
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.about_github) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/dr-kubat/bydRadio")))
                } catch (_: Exception) {
                }
            }
            .show()
    }

    // ---------------------------------------------------------------- update

    /** Проверить новую версию. silent — при запуске: молчим, если обновлений нет. */
    private fun checkForUpdate(silent: Boolean) {
        if (!silent) toast(getString(R.string.update_checking))
        thread {
            val r = Updater.fetchLatest()
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                when {
                    r == null -> if (!silent) toast(getString(R.string.update_error))
                    r.code <= Updater.currentCode() ->
                        if (!silent) toast(getString(R.string.update_latest, BuildConfig.VERSION_NAME))
                    else -> AlertDialog.Builder(this)
                        .setTitle(getString(R.string.update_available, r.name))
                        .setMessage(r.notes.take(600))
                        .setPositiveButton(R.string.update_install) { _, _ -> downloadAndInstall(r) }
                        .setNegativeButton(R.string.later, null)
                        .show()
                }
            }
        }
    }

    private fun downloadAndInstall(r: Updater.Release) {
        if (!Updater.ensureInstallAllowed(this)) {
            toast(getString(R.string.update_allow))
            return
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val msg = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setPadding(pad, pad, pad, pad)
            text = getString(R.string.update_downloading, 0)
        }
        val dlg = AlertDialog.Builder(this).setTitle(r.name).setView(msg).setCancelable(false).show()
        thread {
            try {
                val file = Updater.download(this, r.apkUrl) { p ->
                    runOnUiThread {
                        msg.text = if (p >= 0) getString(R.string.update_downloading, p)
                        else getString(R.string.update_downloading_nosize)
                    }
                }
                runOnUiThread {
                    dlg.dismiss()
                    Updater.install(this, file)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    dlg.dismiss()
                    toast(getString(R.string.update_error))
                }
            }
        }
    }

    /** Вставка сразу многих станций: M3U, PLS или строки «Название | URL». */
    private fun showPasteDialog() {
        val clip = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
            .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
        val edit = bigEdit(getString(R.string.hint_paste), if (clip.contains("http", true)) clip else "", multiline = true)
        AlertDialog.Builder(this)
            .setTitle(R.string.menu_paste)
            .setView(dialogBox(edit))
            .setPositiveButton(R.string.add) { _, _ -> addParsed(Playlists.parse(edit.text.toString())) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun addParsed(pairs: List<Entry>) {
        if (pairs.isEmpty()) {
            toast(getString(R.string.nothing_found))
            return
        }
        toast(getString(R.string.checking))
        thread {
            val resolved = pairs.map { it.copy(url = StreamResolver.resolve(it.url)) }
            runOnUiThread {
                val existing = stations.map { it.url }.toMutableSet()
                var added = 0
                resolved.forEach { (name, url, logo) ->
                    if (existing.add(url)) {
                        stations += Station(StationStore.newId(), name, url, logo)
                        added++
                    }
                }
                refresh()
                toast(getString(R.string.added_n, added))
            }
        }
    }

    private fun importFromUri(uri: Uri) {
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
            addParsed(Playlists.parse(text))
        } catch (e: Exception) {
            toast(getString(R.string.error_prefix) + e.message)
        }
    }

    private fun exportToUri(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { w ->
                w.write("#EXTM3U\n")
                stations.forEach {
                    val attr = if (it.logo.isNotBlank()) " tvg-logo=\"${it.logo}\"" else ""
                    w.write("#EXTINF:-1$attr,${it.name}\n${it.url}\n")
                }
            }
            toast(getString(R.string.exported_n, stations.size))
        } catch (e: Exception) {
            toast(getString(R.string.error_prefix) + e.message)
        }
    }

    /** Открытие .m3u/.pls файла или ссылки «через» приложение. */
    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        intent.action = null // не обрабатывать повторно
        when (data.scheme?.lowercase()) {
            "content", "file" -> importFromUri(data)
            "http", "https" -> showEditDialog(null, data.toString())
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
