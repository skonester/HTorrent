import java.awt.BorderLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.nio.file.Path
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.JTextField

internal fun showSettingsDialog(current: AppSettings, listStatus: String = "", onSave: (AppSettings) -> Unit) {
    fun folderRow(field: JTextField): JPanel {
        val browse = JButton("Browse...").apply {
            addActionListener {
                val chooser = JFileChooser(field.text.ifBlank { null }).apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) field.text = chooser.selectedFile.absolutePath
            }
        }
        return JPanel(BorderLayout(6, 0)).apply { add(field, BorderLayout.CENTER); add(browse, BorderLayout.EAST) }
    }
    fun form(rows: List<Pair<String?, JComponent>>): JPanel = JPanel(GridBagLayout()).apply {
        border = BorderFactory.createEmptyBorder(10, 10, 10, 10)
        rows.forEachIndexed { y, (label, component) ->
            val c = GridBagConstraints().apply { gridy = y; insets = Insets(4, 4, 4, 4); anchor = GridBagConstraints.WEST }
            if (label != null) {
                add(JLabel(label), c.apply { gridx = 0; fill = GridBagConstraints.NONE; weightx = 0.0 })
                add(component, GridBagConstraints().apply { gridy = y; gridx = 1; insets = Insets(4, 4, 4, 4); fill = GridBagConstraints.HORIZONTAL; weightx = 1.0 })
            } else add(component, c.apply { gridx = 0; gridwidth = 2; fill = GridBagConstraints.HORIZONTAL; weightx = 1.0 })
        }
    }
    fun hint(text: String) = JLabel("<html><div style='width:420px;color:#666666'>$text</div></html>")

    val path = JTextField(current.downloadPath, 30)
    val down = JTextField(current.downloadLimitKiB.toString(), 10)
    val up = JTextField(current.uploadLimitKiB.toString(), 10)
    val startNew = JCheckBox("Start new torrents automatically", current.startNewTorrents)
    val resume = JCheckBox("Resume active torrents when HTorrent opens", current.resumeOnLaunch)
    val general = form(listOf(
        "Download folder" to folderRow(path),
        "Download limit (KiB/s, 0 = unlimited)" to down,
        "Upload limit (KiB/s, 0 = unlimited)" to up,
        null to startNew, null to resume,
    ))

    val port = JTextField(current.listenPort.toString(), 8)
    val ratio = JTextField(if (current.seedRatio > 0) String.format(Locale.US, "%.2f", current.seedRatio).trimEnd('0').trimEnd('.') else "0", 8)
    val minutes = JTextField(current.seedMinutes.toString(), 8)
    val publicTrackers = JCheckBox("Add public trackers to public torrents (never to private ones)", current.publicTrackers)
    val trackerList = JTextField(current.trackerListUrl, 30)
    val blocklist = JTextField(current.ipFilterUrl, 30)
    val watch = JTextField(current.watchFolder, 30)
    val torrents = form(listOf(
        "Incoming port (0 = random each launch)" to port,
        "Stop seeding at ratio (0 = keep seeding)" to ratio,
        "Stop seeding after minutes (0 = keep seeding)" to minutes,
        null to hint("Seeding stops at whichever limit comes first. Starting a torrent again after that keeps it seeding until you pause it."),
        null to publicTrackers,
        "Tracker list address (optional)" to trackerList,
        null to hint("A plain-text list with one tracker per line, fetched once a day; for example ngosang/trackerslist on GitHub."),
        "IP blocklist address (optional)" to blocklist,
        null to hint("Peers in the listed ranges are never connected. P2P, eMule .dat and CIDR lists work, plain or gzip/zip; fetched once a week."),
        "Watch folder (optional)" to folderRow(watch),
        null to hint("New .torrent files saved there are added by themselves, checked every 30 seconds." +
            if (listStatus.isNotBlank()) "<br><br>Now: $listStatus" else ""),
    ))
    val tabs = JTabbedPane().apply { addTab("General", general); addTab("Torrents", torrents) }

    if (JOptionPane.showConfirmDialog(null, tabs, "HTorrent Settings", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return
    fun fail(message: String) = JOptionPane.showMessageDialog(null, message, "HTorrent Settings", JOptionPane.ERROR_MESSAGE)
    val download = down.text.trim().toLongOrNull()
    val upload = up.text.trim().toLongOrNull()
    if (download == null || upload == null || download !in 0..1_000_000_000 || upload !in 0..1_000_000_000 || path.text.isBlank()) {
        fail("Enter a download folder and nonnegative whole-number limits."); return
    }
    val normalized = runCatching { Path.of(path.text.trim()).toAbsolutePath().normalize().toString() }.getOrElse { fail("Enter a valid download folder."); return }
    val portValue = port.text.trim().toIntOrNull()?.takeIf { it == 0 || it in 1024..65535 } ?: run { fail("Enter a port from 1024 to 65535, or 0."); return }
    val ratioValue = ratio.text.trim().ifEmpty { "0" }.toDoubleOrNull()?.takeIf { it in 0.0..1000.0 } ?: run { fail("Enter a seeding ratio such as 1.5, or 0."); return }
    val minutesValue = minutes.text.trim().ifEmpty { "0" }.toIntOrNull()?.takeIf { it in 0..525_600 } ?: run { fail("Enter seeding minutes as a whole number, or 0."); return }
    fun web(field: JTextField, what: String): String? {
        val text = field.text.trim()
        if (text.isEmpty() || text.startsWith("https://", true) || text.startsWith("http://", true)) return text
        fail("The $what must start with https:// or http://."); return null
    }
    val listUrl = web(trackerList, "tracker list address") ?: return
    val blockUrl = web(blocklist, "blocklist address") ?: return
    val watchFolder = watch.text.trim().takeIf { it.isNotEmpty() }?.let { text ->
        runCatching { Path.of(text).toAbsolutePath().normalize().toString() }.getOrElse { fail("Enter a valid watch folder."); return }
    } ?: ""
    onSave(current.copy(downloadPath = normalized, downloadLimitKiB = download, uploadLimitKiB = upload,
        startNewTorrents = startNew.isSelected, resumeOnLaunch = resume.isSelected, listenPort = portValue,
        seedRatio = ratioValue, seedMinutes = minutesValue, publicTrackers = publicTrackers.isSelected,
        trackerListUrl = listUrl, ipFilterUrl = blockUrl, watchFolder = watchFolder))
}
