package kg.carradio

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import kotlin.concurrent.thread

/**
 * «Добавить станцию»: разделы (Кыргызстан, страны, жанры, популярные, поиск,
 * недавно удалённые, вручную) и списки станций с добавлением одним нажатием.
 */
class CatalogActivity : AppCompatActivity() {

    companion object {
        /** Результат: пользователь выбрал «Вручную по ссылке». */
        const val EXTRA_MANUAL = "manual"
    }

    private enum class Sort { VOTES, BITRATE, NAME }

    private sealed class Screen(val title: String) {
        class Home(t: String) : Screen(t)
        class Countries(t: String) : Screen(t)
        class Continent(t: String, val countries: List<RadioBrowser.Country>) : Screen(t)
        class Genres(t: String) : Screen(t)
        class Stations(
            t: String,
            val searcher: ((String) -> List<CatalogStation>)? = null,
            val loader: () -> List<CatalogStation>
        ) : Screen(t)
    }

    private sealed class Item {
        class Tile(val icon: Int, val title: String, val sub: String, val action: () -> Unit) : Item()
        class Row(val title: String, val count: String, val action: () -> Unit) : Item()
        class StationItem(val st: CatalogStation) : Item()
    }

    private val stack = ArrayDeque<Screen>()
    private var items: List<Item> = emptyList()
    private var loaded: List<CatalogStation> = emptyList()
    /** Результат поиска по всей базе (Enter в строке поиска); null — показываем обычный список. */
    private var serverResult: List<CatalogStation>? = null
    private var serverQuery = ""
    private var suppressFilter = false
    private var sort = Sort.VOTES
    private var loadToken = 0
    private var addedUrls: MutableSet<String> = mutableSetOf()

    private lateinit var list: RecyclerView
    private lateinit var title: TextView
    private lateinit var search: EditText
    private lateinit var filter: EditText
    private lateinit var progress: ProgressBar
    private lateinit var message: TextView
    private lateinit var sortBar: View
    private lateinit var sortVotes: MaterialButton
    private lateinit var sortBitrate: MaterialButton
    private lateinit var sortName: MaterialButton
    private val adapter = CatalogAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        Themes.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_catalog)
        list = findViewById(R.id.list)
        title = findViewById(R.id.title)
        search = findViewById(R.id.search)
        filter = findViewById(R.id.filter)
        progress = findViewById(R.id.progress)
        message = findViewById(R.id.message)
        sortBar = findViewById(R.id.sortBar)
        sortVotes = findViewById(R.id.sortVotes)
        sortBitrate = findViewById(R.id.sortBitrate)
        sortName = findViewById(R.id.sortName)

        list.layoutManager = GridLayoutManager(this, 2)
        list.adapter = adapter

        findViewById<View>(R.id.btnBack).setOnClickListener { goBack() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })

        search.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                doSearch()
                true
            } else false
        }

        filter.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (suppressFilter || stack.lastOrNull() !is Screen.Stations) return
                if (serverResult != null && s.toString().trim() != serverQuery) serverResult = null
                if (!progress.isShown) showStations()
            }
        })
        filter.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                searchWholeBase()
                true
            } else false
        }

        sortVotes.setOnClickListener { setSort(Sort.VOTES) }
        sortBitrate.setOnClickListener { setSort(Sort.BITRATE) }
        sortName.setOnClickListener { setSort(Sort.NAME) }

        refreshAdded()
        push(Screen.Home(getString(R.string.add_station)))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        render()
    }

    // ---------------------------------------------------------------- навигация

    private fun push(s: Screen) {
        stack.addLast(s)
        open(s)
    }

    private fun goBack() {
        if (stack.size <= 1) {
            finish()
            return
        }
        stack.removeLast()
        open(stack.last())
    }

    private fun open(s: Screen) {
        loadToken++
        title.text = s.title
        search.visibility = if (s is Screen.Home) View.VISIBLE else View.GONE
        sortBar.visibility = if (s is Screen.Stations) View.VISIBLE else View.GONE
        filter.visibility = if (s is Screen.Stations) View.VISIBLE else View.GONE
        suppressFilter = true
        filter.setText("")
        suppressFilter = false
        serverResult = null
        serverQuery = ""
        message.visibility = View.GONE
        progress.visibility = View.GONE
        when (s) {
            is Screen.Home -> showItems(homeItems())
            is Screen.Genres -> showItems(RadioBrowser.GENRES.map { (tag, ru) ->
                Item.Row(ru, "") {
                    push(Screen.Stations(ru, { q -> RadioBrowser.search(tag = tag, name = q) }) { RadioBrowser.search(tag = tag) })
                }
            })
            is Screen.Countries -> load({ countryItems() }) { showItems(it) }
            is Screen.Continent -> showItems(s.countries.sortedBy { it.name }.map { countryRow(it) })
            is Screen.Stations -> load({ s.loader() }) {
                loaded = it
                showStations()
            }
        }
    }

    private fun homeItems(): List<Item> = listOf(
        Item.Tile(R.drawable.ic_star, getString(R.string.cat_kg), getString(R.string.cat_kg_sub)) {
            push(Screen.Stations(getString(R.string.cat_kg)) { RadioBrowser.curated(this) })
        },
        Item.Tile(R.drawable.ic_world, getString(R.string.cat_countries), getString(R.string.cat_countries_sub)) {
            push(Screen.Countries(getString(R.string.cat_countries)))
        },
        Item.Tile(R.drawable.ic_music, getString(R.string.cat_genres), getString(R.string.cat_genres_sub)) {
            push(Screen.Genres(getString(R.string.cat_genres)))
        },
        Item.Tile(R.drawable.ic_trending, getString(R.string.cat_top), getString(R.string.cat_top_sub)) {
            push(Screen.Stations(getString(R.string.cat_top), { q -> RadioBrowser.search(name = q, limit = 200) }) {
                RadioBrowser.search(limit = 200)
            })
        },
        Item.Tile(R.drawable.ic_history, getString(R.string.cat_deleted), getString(R.string.cat_deleted_sub)) {
            push(Screen.Stations(getString(R.string.cat_deleted)) {
                StationStore.deleted(this).map { CatalogStation(it.name, it.url, it.logo, "", "", 0, 0) }
            })
        },
        Item.Tile(R.drawable.ic_link, getString(R.string.cat_manual), getString(R.string.cat_manual_sub)) {
            setResult(RESULT_OK, Intent().putExtra(EXTRA_MANUAL, true))
            finish()
        }
    )

    /** Сверху Казахстан, Узбекистан, Россия; ниже — части света, внутри страны по алфавиту. */
    private fun countryItems(): List<Item> {
        val all = RadioBrowser.countries()
        val pinned = RadioBrowser.PINNED_COUNTRIES.mapNotNull { code -> all.find { it.code == code } }
        val rest = all.filter { it.code !in RadioBrowser.PINNED_COUNTRIES }
        val groups = Continents.ORDER.mapNotNull { (key, name) ->
            val cs = rest.filter { Continents.of(it.code) == key }
            if (cs.isEmpty()) null
            else Item.Row(name, getString(R.string.countries_count, cs.size)) { push(Screen.Continent(name, cs)) }
        }
        return pinned.map { countryRow(it) } + groups
    }

    private fun countryRow(c: RadioBrowser.Country): Item = Item.Row(c.name, c.count.toString()) {
        push(Screen.Stations(c.name, { q -> RadioBrowser.search(country = c.code, name = q, limit = 200) }) {
            RadioBrowser.search(country = c.code, limit = 200)
        })
    }

    private fun doSearch() {
        val q = search.text.toString().trim()
        if (q.length < 2) return
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken, 0)
        push(Screen.Stations(getString(R.string.search_title, q)) { RadioBrowser.search(name = q, limit = 200) })
    }

    // ---------------------------------------------------------------- загрузка и показ

    private fun <T> load(work: () -> T, done: (T) -> Unit) {
        val token = ++loadToken
        showItems(emptyList())
        progress.visibility = View.VISIBLE
        thread {
            val result = runCatching(work)
            runOnUiThread {
                if (isDestroyed || token != loadToken) return@runOnUiThread
                progress.visibility = View.GONE
                result.fold(
                    onSuccess = { done(it) },
                    onFailure = { showMessage(getString(R.string.catalog_error)) }
                )
            }
        }
    }

    private fun showMessage(text: String) {
        message.text = text
        message.visibility = View.VISIBLE
    }

    private fun setSort(s: Sort) {
        sort = s
        showStations()
    }

    /** Enter в строке поиска списка: искать по всей базе в этой стране/жанре, а не только среди загруженных. */
    private fun searchWholeBase() {
        val s = stack.lastOrNull() as? Screen.Stations ?: return
        val q = filter.text.toString().trim()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(filter.windowToken, 0)
        val searcher = s.searcher
        if (q.length < 2 || searcher == null) return
        load({ searcher(q) }) {
            serverResult = it
            serverQuery = q
            showStations()
        }
    }

    private fun showStations() {
        listOf(sortVotes to Sort.VOTES, sortBitrate to Sort.BITRATE, sortName to Sort.NAME).forEach { (b, v) ->
            val on = v == sort
            b.backgroundTintList = this.attrColors(if (on) R.attr.crAccent else R.attr.crButton)
            b.setTextColor(this.attrColor(if (on) R.attr.crOnAccent else R.attr.crText))
        }
        val q = filter.text.toString().trim().lowercase()
        val base = serverResult ?: loaded
        val shown = if (q.isEmpty() || serverResult != null) base else base.filter { it.name.lowercase().contains(q) }
        val sorted = when (sort) {
            Sort.VOTES -> shown.sortedByDescending { it.votes }
            Sort.BITRATE -> shown.sortedByDescending { it.bitrate }
            Sort.NAME -> shown.sortedBy { it.name.lowercase() }
        }
        message.visibility = View.GONE
        showItems(sorted.map { Item.StationItem(it) })
        if (shown.isEmpty()) showMessage(getString(R.string.catalog_empty))
    }

    private fun showItems(newItems: List<Item>) {
        items = newItems
        render()
    }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun render() {
        val w = resources.configuration.screenWidthDp
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val span = when (items.firstOrNull()) {
            is Item.Tile -> if (landscape) 3 else 2
            is Item.Row -> maxOf(1, w / 260)
            is Item.StationItem -> maxOf(1, w / 380)
            null -> 1
        }
        (list.layoutManager as GridLayoutManager).spanCount = span
        adapter.notifyDataSetChanged()
        list.scrollToPosition(0)
    }

    // ---------------------------------------------------------------- добавление

    private fun refreshAdded() {
        addedUrls = StationStore.load(this).map { it.url }.toMutableSet()
    }

    private fun toggle(st: CatalogStation) {
        if (st.url in addedUrls) {
            StationStore.removeByUrl(this, st.url)
            Toast.makeText(this, getString(R.string.removed_one, st.name), Toast.LENGTH_SHORT).show()
        } else {
            StationStore.addStation(this, st.name, st.url, st.logo, st.bitrate, st.streams)
            Toast.makeText(this, getString(R.string.added_one, st.name), Toast.LENGTH_SHORT).show()
        }
        refreshAdded()
        val i = items.indexOfFirst { it is Item.StationItem && it.st.url == st.url }
        if (i >= 0) adapter.notifyItemChanged(i)
    }

    // ---------------------------------------------------------------- список

    private inner class CatalogAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val TILE = 0
        private val ROW = 1
        private val STATION = 2

        override fun getItemCount() = items.size

        override fun getItemViewType(position: Int) = when (items[position]) {
            is Item.Tile -> TILE
            is Item.Row -> ROW
            is Item.StationItem -> STATION
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            val layout = when (viewType) {
                TILE -> R.layout.item_catalog_tile
                ROW -> R.layout.item_catalog_row
                else -> R.layout.item_catalog_station
            }
            return object : RecyclerView.ViewHolder(inf.inflate(layout, parent, false)) {}
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            val v = h.itemView
            when (val item = items[position]) {
                is Item.Tile -> {
                    v.findViewById<ImageView>(R.id.icon).setImageResource(item.icon)
                    v.findViewById<TextView>(R.id.title).text = item.title
                    v.findViewById<TextView>(R.id.sub).text = item.sub
                    v.setOnClickListener { _ -> item.action() }
                }
                is Item.Row -> {
                    v.findViewById<TextView>(R.id.title).text = item.title
                    v.findViewById<TextView>(R.id.count).text = item.count
                    v.setOnClickListener { _ -> item.action() }
                }
                is Item.StationItem -> {
                    val st = item.st
                    v.findViewById<TextView>(R.id.name).text = st.name
                    v.findViewById<TextView>(R.id.sub).text = st.subtitle
                    val initials = v.findViewById<TextView>(R.id.initials)
                    initials.text = st.name.trim().take(2).uppercase()
                    initials.visibility = View.VISIBLE
                    LogoLoader.load(v.findViewById(R.id.logo), st.logo, persist = false) { has ->
                        initials.visibility = if (has) View.GONE else View.VISIBLE
                    }
                    val added = st.url in addedUrls
                    val btn = v.findViewById<MaterialButton>(R.id.toggle)
                    btn.setIconResource(if (added) R.drawable.ic_check else R.drawable.ic_add)
                    btn.backgroundTintList = this@CatalogActivity.attrColors(if (added) R.attr.crTileActive else R.attr.crButton)
                    btn.iconTint = this@CatalogActivity.attrColors(if (added) R.attr.crAccent else R.attr.crText)
                    btn.setOnClickListener { toggle(st) }
                    v.setOnClickListener { toggle(st) }
                }
            }
        }
    }
}
