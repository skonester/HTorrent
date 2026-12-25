import com.htorrent.search.TorznabSource
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridLayout
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JTextField

/** The user's Torznab indexers (each Jackett or Prowlarr indexer has a Torznab address and an API key). */
internal class IndexerStore(private val file: Path) {
    fun load(): List<TorznabSource> {
        if (!Files.exists(file)) return emptyList()
        val p = Properties()
        runCatching { Files.newInputStream(file).use(p::load) }
        val count = p.getProperty("count")?.toIntOrNull()?.coerceIn(0, 100) ?: 0
        return (0 until count).mapNotNull { i ->
            val url = p.getProperty("$i.url")?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) } ?: return@mapNotNull null
            TorznabSource(p.getProperty("$i.id") ?: java.util.UUID.randomUUID().toString(), p.getProperty("$i.name")?.ifBlank { null } ?: hostOf(url), url,
                p.getProperty("$i.key").orEmpty())
        }
    }

    fun save(list: List<TorznabSource>) {
        val p = Properties()
        p.setProperty("count", list.size.toString())
        list.forEachIndexed { i, s ->
            p.setProperty("$i.id", s.id); p.setProperty("$i.name", s.name); p.setProperty("$i.url", s.url); p.setProperty("$i.key", s.apiKey)
        }
        Files.createDirectories(file.toAbsolutePath().parent)
        val temp = Files.createTempFile(file.toAbsolutePath().parent, "torznab", ".tmp")
        try {
            Files.newOutputStream(temp).use { p.store(it, "HTorrent Torznab indexers") }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temp) }
    }

    companion object {
        fun hostOf(url: String) = runCatching { java.net.URI(url).host }.getOrNull() ?: "Torznab"
    }
}

/** Lists the indexers with Add and Remove; returns the new list, or null when cancelled. */
internal fun showIndexersDialog(current: List<TorznabSource>): List<TorznabSource>? {
    val model = DefaultListModel<TorznabSource>().apply { current.forEach(::addElement) }
    val list = JList(model).apply {
        cellRenderer = javax.swing.ListCellRenderer { l, value, _, selected, _ ->
            JLabel("${value.name}  —  ${value.url}").apply {
                isOpaque = true
                background = if (selected) l.selectionBackground else l.background
                foreground = if (selected) l.selectionForeground else l.foreground
                border = javax.swing.BorderFactory.createEmptyBorder(3, 6, 3, 6)
            }
        }
    }
    val add = JButton("Add...").apply {
        addActionListener {
            val name = JTextField(24); val url = JTextField(36); val key = JPasswordField(24)
            val form = JPanel(GridLayout(0, 1, 4, 4)).apply {
                add(JLabel("Name (optional)")); add(name)
                add(JLabel("Torznab address (from Jackett's or Prowlarr's indexer list)")); add(url)
                add(JLabel("API key")); add(key)
            }
            if (JOptionPane.showConfirmDialog(null, form, "Add Torznab Indexer", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return@addActionListener
            val address = url.text.trim()
            if (!address.startsWith("http://", true) && !address.startsWith("https://", true)) {
                JOptionPane.showMessageDialog(null, "The address must start with http:// or https://", "Add Torznab Indexer", JOptionPane.ERROR_MESSAGE)
                return@addActionListener
            }
            model.addElement(TorznabSource(name = name.text.trim().ifEmpty { IndexerStore.hostOf(address) }, url = address, apiKey = String(key.password).trim()))
        }
    }
    val remove = JButton("Remove").apply { addActionListener { list.selectedIndices.reversed().forEach(model::remove) } }
    val panel = JPanel(BorderLayout(8, 8)).apply {
        add(JLabel("<html><div style='width:460px'>Search your own indexers through Jackett or Prowlarr. Copy an indexer's Torznab feed address and the API key from their web page; HTorrent searches it next to the built-in sources.</div></html>"), BorderLayout.NORTH)
        add(JScrollPane(list).apply { preferredSize = Dimension(520, 180) }, BorderLayout.CENTER)
        add(JPanel().apply { add(add); add(remove) }, BorderLayout.SOUTH)
    }
    if (JOptionPane.showConfirmDialog(null, panel, "Torznab Indexers", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return null
    return (0 until model.size()).map(model::get)
}
