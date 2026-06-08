/*
 * Hurricane Updater
 *
 * This source file was developed with assistance from GitHub Copilot,
 * powered by the GPT-5.5 model, and reviewed/maintained by the project owner.
 *
 * The updater is designed specifically for the Hurricane Haven & Hearth client.
 * It uses the configured GitHub repository Release folder as its update source,
 * compares files against a remote manifest, downloads changed files, verifies
 * SHA-256 hashes, stages replacements, creates backups, supports rollback, and
 * allows cancellation during updates.
 *
 * This updater can also be adapted for other custom clients by changing the
 * hardcoded repository settings, release folder layout, launch/update behavior,
 * and manifest expectations in this source file.
 *
 * For an example of the expected Release folder and manifest generation process,
 * see the Hurricane client repository:
 * https://github.com/Nightdawg/Hurricane
 */

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class Main {
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new UpdaterFrame().setVisible(true));
    }

    private static final class UpdaterFrame extends JFrame {
        private static final String GITHUB_OWNER = "Nightdawg";
        private static final String GITHUB_REPO = "Hurricane";
        private static final String GITHUB_BRANCH = "master";
        private static final String RELEASE_FOLDER = "Release";
        private static final int DEFAULT_MAX_PARALLEL_DOWNLOADS = 6;
        private static final int MIN_PARALLEL_DOWNLOADS = 1;
        private static final int MAX_PARALLEL_DOWNLOADS = 32;
        private static final int DEFAULT_BACKUP_FOLDERS_TO_KEEP = 3;
        private static final int MIN_BACKUP_FOLDERS_TO_KEEP = 1;
        private static final int MAX_BACKUP_FOLDERS_TO_KEEP = 20;
        private static final String SETTINGS_FILE_NAME = ".hurricane-updater.properties";
        private static final String MAX_PARALLEL_DOWNLOADS_PROPERTY = "maxParallelDownloads";
        private static final String BACKUP_FOLDERS_TO_KEEP_PROPERTY = "backupFoldersToKeep";
        private static final String SOURCE_DESCRIPTION = "https://github.com/" + GITHUB_OWNER + "/" + GITHUB_REPO
                + "/tree/" + GITHUB_BRANCH + "/" + RELEASE_FOLDER;

        private final JTextField installFolderField = new JTextField(Paths.get("").toAbsolutePath().toString());
        private final JTextField maxParallelDownloadsField = new JTextField(String.valueOf(DEFAULT_MAX_PARALLEL_DOWNLOADS), 4);
        private final JTextField backupFoldersToKeepField = new JTextField(String.valueOf(DEFAULT_BACKUP_FOLDERS_TO_KEEP), 4);
        private final JCheckBox removeStaleFilesBox = new JCheckBox("Remove files that are no longer in the remote manifest");
        private final JButton updateButton = new JButton("Check and Update");
        private final JButton pauseButton = new JButton("Pause");
        private final JButton browseButton = new JButton("Browse...");
        private final JProgressBar progressBar = new JProgressBar();
        private final JTextArea logArea = new JTextArea(14, 72);
        private SwingWorker<Void, ProgressEvent> currentWorker;
        private PauseController pauseController;
        private boolean closeAfterCancel;

        private UpdaterFrame() {
            super("Hurricane Updater");
            setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent event) {
                    closeUpdater();
                }
            });
            setLayout(new BorderLayout(10, 10));
            loadSavedSettings();
            add(createSettingsPanel(), BorderLayout.NORTH);
            add(createLogPanel(), BorderLayout.CENTER);
            add(createActionsPanel(), BorderLayout.SOUTH);
            pack();
            setMinimumSize(new Dimension(760, 520));
            setLocationRelativeTo(null);
        }

        private JPanel createSettingsPanel() {
            JPanel panel = new JPanel(new GridBagLayout());
            panel.setBorder(BorderFactory.createTitledBorder("Update settings"));
            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(4, 6, 4, 6);
            c.fill = GridBagConstraints.HORIZONTAL;

            c.gridx = 0;
            c.gridy = 0;
            c.gridwidth = 1;
            c.weightx = 0;
            panel.add(new JLabel("Update source"), c);

            c.gridx = 1;
            c.gridwidth = 2;
            c.weightx = 1;
            panel.add(new JLabel(SOURCE_DESCRIPTION), c);

            c.gridx = 0;
            c.gridy = 1;
            c.gridwidth = 1;
            c.weightx = 0;
            panel.add(new JLabel("Install folder"), c);

            c.gridx = 1;
            c.weightx = 1;
            panel.add(installFolderField, c);

            c.gridx = 2;
            c.weightx = 0;
            panel.add(browseButton, c);
            browseButton.addActionListener(event -> chooseInstallFolder());

            c.gridx = 1;
            c.gridy = 2;
            c.gridwidth = 2;
            panel.add(removeStaleFilesBox, c);

            c.gridx = 0;
            c.gridy = 3;
            c.gridwidth = 1;
            c.weightx = 0;
            panel.add(new JLabel("Max parallel downloads"), c);

            c.gridx = 1;
            c.weightx = 0;
            panel.add(maxParallelDownloadsField, c);

            c.gridx = 2;
            c.weightx = 1;
            panel.add(new JLabel("Higher is faster, but may be less stable on weak connections. Default: 6."), c);

            c.gridx = 0;
            c.gridy = 4;
            c.gridwidth = 1;
            c.weightx = 0;
            panel.add(new JLabel("Backups to keep"), c);

            c.gridx = 1;
            c.weightx = 0;
            panel.add(backupFoldersToKeepField, c);

            c.gridx = 2;
            c.weightx = 1;
            panel.add(new JLabel("Number of .updater-backup folders to keep after successful updates. Default: 3."), c);

            return panel;
        }

        private JScrollPane createLogPanel() {
            logArea.setEditable(false);
            JScrollPane pane = new JScrollPane(logArea);
            pane.setBorder(BorderFactory.createTitledBorder("Update log"));
            return pane;
        }

        private JPanel createActionsPanel() {
            JPanel panel = new JPanel(new BorderLayout(8, 8));
            progressBar.setStringPainted(true);
            progressBar.setString("Idle");
            JPanel buttons = new JPanel(new GridBagLayout());
            GridBagConstraints c = new GridBagConstraints();
            c.insets = new Insets(0, 4, 0, 0);
            panel.add(progressBar, BorderLayout.CENTER);
            buttons.add(pauseButton, c);
            buttons.add(updateButton, c);
            panel.add(buttons, BorderLayout.EAST);
            pauseButton.setVisible(false);
            pauseButton.addActionListener(event -> togglePause());
            updateButton.addActionListener(event -> {
                if (currentWorker != null && !currentWorker.isDone()) {
                    cancelUpdate(false);
                } else {
                    runUpdate();
                }
            });
            return panel;
        }

        private void chooseInstallFolder() {
            JFileChooser chooser = new JFileChooser(installFolderField.getText());
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                installFolderField.setText(chooser.getSelectedFile().toPath().toString());
            }
        }

        private void runUpdate() {
            UpdateConfig config;
            try {
                config = readConfig();
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Invalid settings", JOptionPane.ERROR_MESSAGE);
                return;
            }
            try {
                saveSettings(config.maxParallelDownloads(), config.backupFoldersToKeep());
            } catch (IOException ex) {
                JOptionPane.showMessageDialog(
                        this,
                        "Updater settings could not be saved:\n" + ex.getMessage(),
                        "Settings warning",
                        JOptionPane.WARNING_MESSAGE
                );
            }

            setUpdating(true);
            logArea.setText("");
            pauseController = new PauseController();
            currentWorker = new SwingWorker<>() {
                @Override
                protected Void doInBackground() throws Exception {
                    new Updater(config, pauseController).update(event -> {
                        publish(event);
                        setProgress(event.percent());
                    });
                    return null;
                }

                @Override
                protected void process(List<ProgressEvent> chunks) {
                    for (ProgressEvent event : chunks) {
                        progressBar.setValue(event.percent());
                        progressBar.setString(event.progressBarMessage() != null
                                ? event.percent() + "% - " + event.progressBarMessage()
                                : event.percent() + "%");
                        if (event.logMessage()) {
                            log(event.message());
                        }
                    }
                }

                @Override
                protected void done() {
                    setUpdating(false);
                    try {
                        get();
                        progressBar.setValue(100);
                        progressBar.setString("Complete");
                        log("Done.");
                    } catch (CancellationException ex) {
                        progressBar.setString("Canceled");
                        log("Update canceled.");
                    } catch (Exception ex) {
                        progressBar.setString("Failed");
                        String message = rootMessage(ex);
                        log("ERROR: " + message);
                        JOptionPane.showMessageDialog(UpdaterFrame.this, message, "Update failed", JOptionPane.ERROR_MESSAGE);
                    } finally {
                        currentWorker = null;
                        pauseController = null;
                        if (closeAfterCancel) {
                            closeAfterCancel = false;
                            saveSettingsAndExit();
                        }
                    }
                }
            };
            currentWorker.execute();
        }

        private void togglePause() {
            if (pauseController == null || currentWorker == null || currentWorker.isDone()) {
                return;
            }
            if (pauseController.isPaused()) {
                pauseController.resume();
                pauseButton.setText("Pause");
                progressBar.setString("Resuming...");
                log("Update resumed.");
            } else {
                pauseController.pause();
                pauseButton.setText("Resume");
                progressBar.setString("Paused");
                log("Update paused.");
            }
        }

        private void closeUpdater() {
            if (currentWorker != null && !currentWorker.isDone()) {
                boolean wasPaused = pauseController != null && pauseController.isPaused();
                if (!wasPaused && pauseController != null) {
                    pauseController.pause();
                    pauseButton.setText("Resume");
                    progressBar.setString("Paused");
                    log("Update paused while close confirmation is open.");
                }
                Object[] options = {"Cancel and Close", "Resume Update"};
                int choice = JOptionPane.showOptionDialog(
                        this,
                        "An update is currently running. Canceling will stop the update safely before closing.",
                        "Update in progress",
                        JOptionPane.DEFAULT_OPTION,
                        JOptionPane.WARNING_MESSAGE,
                        null,
                        options,
                        options[1]
                );
                if (choice == 0) {
                    cancelUpdate(true);
                } else if (!wasPaused && pauseController != null && currentWorker != null && !currentWorker.isDone()) {
                    pauseController.resume();
                    pauseButton.setText("Pause");
                    progressBar.setString("Resuming...");
                    log("Update resumed.");
                }
                return;
            }
            saveSettingsAndExit();
        }

        private void cancelUpdate(boolean closeAfterCancel) {
            this.closeAfterCancel = closeAfterCancel;
            if (pauseController != null && pauseController.isPaused()) {
                pauseController.resume();
            }
            updateButton.setEnabled(false);
            pauseButton.setEnabled(false);
            progressBar.setString(closeAfterCancel ? "Canceling before close..." : "Canceling...");
            log(closeAfterCancel
                    ? "Cancel and close requested. Waiting for the current operation to stop safely..."
                    : "Cancel requested. Waiting for the current operation to stop safely...");
            currentWorker.cancel(true);
        }

        private void saveSettingsAndExit() {
            try {
                saveSettings(readMaxParallelDownloads(), readBackupFoldersToKeep());
            } catch (IllegalArgumentException | IOException ex) {
                JOptionPane.showMessageDialog(
                        this,
                        "Updater settings could not be saved:\n" + ex.getMessage(),
                        "Settings warning",
                        JOptionPane.WARNING_MESSAGE
                );
            }
            dispose();
            System.exit(0);
        }

        private UpdateConfig readConfig() {
            String installFolder = installFolderField.getText().trim();
            if (installFolder.isEmpty()) {
                throw new IllegalArgumentException("Install folder is required.");
            }
            int maxParallelDownloads = readMaxParallelDownloads();
            int backupFoldersToKeep = readBackupFoldersToKeep();
            return new UpdateConfig(
                    GITHUB_OWNER,
                    GITHUB_REPO,
                    GITHUB_BRANCH,
                    RELEASE_FOLDER,
                    Paths.get(installFolder),
                    removeStaleFilesBox.isSelected(),
                    maxParallelDownloads,
                    backupFoldersToKeep
            );
        }

        private int readMaxParallelDownloads() {
            String value = maxParallelDownloadsField.getText().trim();
            return parseMaxParallelDownloads(value);
        }

        private int readBackupFoldersToKeep() {
            String value = backupFoldersToKeepField.getText().trim();
            return parseBackupFoldersToKeep(value);
        }

        private void loadSavedSettings() {
            Path settingsPath = settingsPath();
            if (!Files.isRegularFile(settingsPath)) {
                return;
            }
            Properties properties = new Properties();
            try (InputStream input = Files.newInputStream(settingsPath)) {
                properties.load(input);
                String maxParallelDownloads = properties.getProperty(MAX_PARALLEL_DOWNLOADS_PROPERTY);
                if (maxParallelDownloads != null && !maxParallelDownloads.isBlank()) {
                    int parsed = parseMaxParallelDownloads(maxParallelDownloads.trim());
                    maxParallelDownloadsField.setText(String.valueOf(parsed));
                }
                String backupFoldersToKeep = properties.getProperty(BACKUP_FOLDERS_TO_KEEP_PROPERTY);
                if (backupFoldersToKeep != null && !backupFoldersToKeep.isBlank()) {
                    int parsed = parseBackupFoldersToKeep(backupFoldersToKeep.trim());
                    backupFoldersToKeepField.setText(String.valueOf(parsed));
                }
            } catch (IOException | IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(
                        this,
                        "Saved updater settings could not be loaded. Using defaults instead.\n" + ex.getMessage(),
                        "Settings warning",
                        JOptionPane.WARNING_MESSAGE
                );
            }
        }

        private void saveSettings(int maxParallelDownloads, int backupFoldersToKeep) throws IOException {
            Path settingsPath = settingsPath();
            Properties properties = new Properties();
            properties.setProperty(MAX_PARALLEL_DOWNLOADS_PROPERTY, String.valueOf(maxParallelDownloads));
            properties.setProperty(BACKUP_FOLDERS_TO_KEEP_PROPERTY, String.valueOf(backupFoldersToKeep));
            try (OutputStream output = Files.newOutputStream(settingsPath)) {
                properties.store(output, "Hurricane Updater settings");
            }
        }

        private int parseMaxParallelDownloads(String value) {
            try {
                int parsed = Integer.parseInt(value);
                if (parsed < MIN_PARALLEL_DOWNLOADS || parsed > MAX_PARALLEL_DOWNLOADS) {
                    throw new IllegalArgumentException("Max parallel downloads must be between "
                            + MIN_PARALLEL_DOWNLOADS + " and " + MAX_PARALLEL_DOWNLOADS + ".");
                }
                return parsed;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Max parallel downloads must be a whole number.");
            }
        }

        private int parseBackupFoldersToKeep(String value) {
            try {
                int parsed = Integer.parseInt(value);
                if (parsed < MIN_BACKUP_FOLDERS_TO_KEEP || parsed > MAX_BACKUP_FOLDERS_TO_KEEP) {
                    throw new IllegalArgumentException("Backups to keep must be between "
                            + MIN_BACKUP_FOLDERS_TO_KEEP + " and " + MAX_BACKUP_FOLDERS_TO_KEEP + ".");
                }
                return parsed;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Backups to keep must be a whole number.");
            }
        }

        private Path settingsPath() {
            return Paths.get(System.getProperty("user.home"), SETTINGS_FILE_NAME);
        }

        private void setUpdating(boolean updating) {
            updateButton.setText(updating ? "Cancel" : "Check and Update");
            updateButton.setEnabled(true);
            pauseButton.setVisible(updating);
            pauseButton.setEnabled(updating);
            pauseButton.setText("Pause");
            browseButton.setEnabled(!updating);
            maxParallelDownloadsField.setEnabled(!updating);
            backupFoldersToKeepField.setEnabled(!updating);
            installFolderField.setEnabled(!updating);
            removeStaleFilesBox.setEnabled(!updating);
        }

        private void log(String message) {
            logArea.append(message + System.lineSeparator());
            logArea.setCaretPosition(logArea.getDocument().getLength());
        }

        private String rootMessage(Exception ex) {
            Throwable current = ex;
            while (current.getCause() != null) {
                current = current.getCause();
            }
            return current.getMessage() == null ? current.toString() : current.getMessage();
        }
    }

    private record UpdateConfig(
            String owner,
            String repo,
            String branch,
            String releaseFolder,
            Path installFolder,
            boolean removeStaleFiles,
            int maxParallelDownloads,
            int backupFoldersToKeep
    ) {
        private URI manifestUri() {
            return URI.create(rawBaseUri() + "/" + encodePath(releaseFolder) + "/manifest.json");
        }

        private URI fileUri(String manifestPath) {
            return URI.create(rawBaseUri() + "/" + encodePath(releaseFolder) + "/" + encodePath(manifestPath));
        }

        private String rawBaseUri() {
            return "https://raw.githubusercontent.com/"
                    + encodePath(owner) + "/"
                    + encodePath(repo) + "/"
                    + encodePath(branch);
        }
    }

    private record ManifestEntry(String path, long size, String sha256) {
        private ManifestEntry {
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException("Manifest contains a file with a blank path.");
            }
            if (size < 0) {
                throw new IllegalArgumentException("Manifest entry has a negative size: " + path);
            }
            if (sha256 == null || !sha256.matches("(?i)[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Manifest entry has an invalid SHA-256 hash: " + path);
            }
            validateRelativePath(path);
            sha256 = sha256.toLowerCase(Locale.ROOT);
        }
    }

    private record UpdateManifest(List<ManifestEntry> files) {
        private Map<String, ManifestEntry> byPath() {
            Map<String, ManifestEntry> result = new LinkedHashMap<>();
            for (ManifestEntry file : files) {
                if (result.put(file.path(), file) != null) {
                    throw new IllegalArgumentException("Manifest contains duplicate path: " + file.path());
                }
            }
            return result;
        }
    }

    private record ProgressEvent(String message, int percent, boolean logMessage, String progressBarMessage) {
        private ProgressEvent(String message, int percent) {
            this(message, percent, true, null);
        }

        private ProgressEvent {
            percent = Math.max(0, Math.min(100, percent));
        }
    }

    private interface ProgressListener {
        void onProgress(ProgressEvent event);
    }

    private static final class PauseController {
        private boolean paused;

        private synchronized void pause() {
            paused = true;
        }

        private synchronized void resume() {
            paused = false;
            notifyAll();
        }

        private synchronized boolean isPaused() {
            return paused;
        }

        private synchronized void waitIfPaused() throws InterruptedException {
            while (paused) {
                wait();
            }
        }
    }

    private static final class Updater {
        private static final int MAX_DOWNLOAD_ATTEMPTS = 3;
        private static final long RETRY_DELAY_MILLIS = 750;

        private final UpdateConfig config;
        private final PauseController pauseController;
        private final HttpClient httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();

        private Updater(UpdateConfig config, PauseController pauseController) {
            this.config = config;
            this.pauseController = pauseController;
        }

        private void update(ProgressListener progress) throws Exception {
            Files.createDirectories(config.installFolder());
            Path tempDir = config.installFolder().resolve(".updater-tmp-" + UUID.randomUUID());
            try {
                Files.createDirectories(tempDir);
                checkCanceled();
                checkPaused();
                progress.onProgress(new ProgressEvent("Fetching remote manifest...", 2));
                String remoteManifestText = fetchText(config.manifestUri());
                checkCanceled();
                checkPaused();
                UpdateManifest remoteManifest = ManifestParser.parse(remoteManifestText);
                Map<String, ManifestEntry> remoteFiles = remoteManifest.byPath();
                if (!Files.isRegularFile(config.installFolder().resolve("manifest.json"))) {
                    progress.onProgress(new ProgressEvent("No local manifest found. Performing first-time install.", 4));
                }

                List<ManifestEntry> downloads = findChangedFiles(remoteManifest.files(), progress);
                progress.onProgress(new ProgressEvent(downloads.size() + " file(s) need to be downloaded.", 15));

                boolean hasStaleFiles = config.removeStaleFiles() && hasStaleFiles(remoteFiles.keySet());
                if (downloads.isEmpty() && !hasStaleFiles && localManifestMatches(remoteFiles)) {
                    progress.onProgress(new ProgressEvent("Client is already up to date.", 100));
                    return;
                }

                Path stageDir = tempDir.resolve("stage");
                downloadAndVerify(downloads, stageDir, progress);

                Path backupDir = config.installFolder()
                        .resolve(".updater-backup")
                        .resolve(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()));
                applyChanges(downloads, stageDir, backupDir, remoteFiles, remoteManifestText, progress);
                cleanupOldBackups(progress);
            } finally {
                deleteRecursively(tempDir);
            }
        }

        private String fetchText(URI uri) throws IOException, InterruptedException {
            HttpRequest request = HttpRequest.newBuilder(uri).GET().build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IOException("Failed to fetch " + uri + " (HTTP " + response.statusCode() + ").");
            }
            return response.body();
        }

        private List<ManifestEntry> findChangedFiles(List<ManifestEntry> remoteFiles, ProgressListener progress) throws Exception {
            List<ManifestEntry> downloads = new ArrayList<>();
            int total = Math.max(remoteFiles.size(), 1);
            progress.onProgress(new ProgressEvent("Checking local files...", 5));
            for (int i = 0; i < remoteFiles.size(); i++) {
                checkCanceled();
                checkPaused();
                ManifestEntry entry = remoteFiles.get(i);
                if (isManifestFile(entry.path())) {
                    continue;
                }
                Path target = resolveInstallPath(entry.path());
                if (!Files.isRegularFile(target) || Files.size(target) != entry.size() || !sha256(target).equals(entry.sha256())) {
                    downloads.add(entry);
                }
                int percent = 5 + ((i + 1) * 10 / total);
                int checked = i + 1;
                if (checked == total || checked % 100 == 0) {
                    progress.onProgress(new ProgressEvent("Checked " + checked + " / " + total + " files...", percent));
                }
            }
            progress.onProgress(new ProgressEvent(total + " file(s) checked.", 15));
            return downloads;
        }

        private boolean localManifestMatches(Map<String, ManifestEntry> remoteFiles) throws IOException {
            Path localManifestPath = config.installFolder().resolve("manifest.json");
            if (!Files.isRegularFile(localManifestPath)) {
                return false;
            }
            try {
                UpdateManifest localManifest = ManifestParser.parse(Files.readString(localManifestPath, StandardCharsets.UTF_8));
                return localManifest.byPath().equals(remoteFiles);
            } catch (IllegalArgumentException ex) {
                return false;
            }
        }

        private boolean hasStaleFiles(Set<String> remotePaths) throws IOException, InterruptedException {
            Path localManifestPath = config.installFolder().resolve("manifest.json");
            if (!Files.isRegularFile(localManifestPath)) {
                return false;
            }
            UpdateManifest localManifest = ManifestParser.parse(Files.readString(localManifestPath, StandardCharsets.UTF_8));
            for (ManifestEntry localEntry : localManifest.files()) {
                checkCanceled();
                if (!remotePaths.contains(localEntry.path()) && !isManifestFile(localEntry.path())) {
                    Path stale = resolveInstallPath(localEntry.path());
                    if (Files.exists(stale)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private void downloadAndVerify(List<ManifestEntry> downloads, Path stageDir, ProgressListener progress) throws Exception {
            if (downloads.isEmpty()) {
                return;
            }
            int workers = Math.min(config.maxParallelDownloads(), downloads.size());
            ExecutorService executor = Executors.newFixedThreadPool(workers);
            CompletionService<ManifestEntry> completionService = new ExecutorCompletionService<>(executor);
            DownloadProgress downloadProgress = new DownloadProgress(totalDownloadSize(downloads), progress);
            progress.onProgress(new ProgressEvent("Downloading with " + workers + " parallel connection(s)...", 15));

            try {
                for (ManifestEntry entry : downloads) {
                    completionService.submit(() -> {
                        checkCanceled();
                        checkPaused();
                        Path staged = stageDir.resolve(entry.path().replace("/", java.io.File.separator));
                        Files.createDirectories(staged.getParent());
                        downloadAndVerifyOne(entry, staged, downloadProgress);
                        return entry;
                    });
                }

                for (int completed = 1; completed <= downloads.size(); completed++) {
                    checkCanceled();
                    checkPaused();
                    ManifestEntry entry = completionService.take().get();
                    progress.onProgress(new ProgressEvent(
                            "Downloaded and verified " + entry.path(),
                            downloadProgress.percent(),
                            true,
                            downloadProgress.statusMessage()
                    ));
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw ex;
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof Exception exception) {
                    throw exception;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw new IOException("Download failed.", cause);
            } finally {
                executor.shutdownNow();
            }
        }

        private long totalDownloadSize(List<ManifestEntry> downloads) {
            long total = 0;
            for (ManifestEntry entry : downloads) {
                total += entry.size();
            }
            return Math.max(total, 1);
        }

        private void downloadAndVerifyOne(ManifestEntry entry, Path staged, DownloadProgress downloadProgress) throws Exception {
            Exception lastFailure = null;
            for (int attempt = 1; attempt <= MAX_DOWNLOAD_ATTEMPTS; attempt++) {
                try {
                    checkCanceled();
                    checkPaused();
                    downloadProgress.setFileBytes(entry.path(), 0);
                    Files.deleteIfExists(staged);
                    downloadToFile(entry, staged, downloadProgress);
                    checkCanceled();
                    long downloadedSize = Files.size(staged);
                    if (downloadedSize != entry.size()) {
                        throw new IOException("Downloaded size mismatch for " + entry.path()
                                + ": expected " + entry.size() + ", got " + downloadedSize + ".");
                    }
                    String downloadedHash = sha256(staged);
                    if (!downloadedHash.equals(entry.sha256())) {
                        throw new IOException("Downloaded SHA-256 mismatch for " + entry.path() + ".");
                    }
                    return;
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw ex;
                } catch (IOException | NoSuchAlgorithmException ex) {
                    lastFailure = ex;
                    if (attempt == MAX_DOWNLOAD_ATTEMPTS) {
                        break;
                    }
                    sleepBeforeRetry();
                }
            }
            throw new IOException("Failed to download " + entry.path()
                    + " after " + MAX_DOWNLOAD_ATTEMPTS + " attempt(s).", lastFailure);
        }

        private static final class DownloadProgress {
            private final long totalBytes;
            private final ProgressListener progress;
            private final Map<String, Long> fileBytes = new LinkedHashMap<>();
            private int lastPercent = 14;

            private DownloadProgress(long totalBytes, ProgressListener progress) {
                this.totalBytes = totalBytes;
                this.progress = progress;
            }

            private synchronized void setFileBytes(String path, long bytes) {
                long previous = fileBytes.getOrDefault(path, 0L);
                fileBytes.put(path, bytes);
                long downloadedBytes = 0;
                for (long fileByteCount : fileBytes.values()) {
                    downloadedBytes += fileByteCount;
                }
                int percent = 15 + (int) Math.min(50, (downloadedBytes * 50) / totalBytes);
                if (downloadedBytes > 0 && percent > lastPercent) {
                    lastPercent = percent;
                    progress.onProgress(new ProgressEvent(statusMessage(downloadedBytes), percent, false, statusMessage(downloadedBytes)));
                } else if (bytes < previous) {
                    fileBytes.put(path, bytes);
                }
            }

            private synchronized int percent() {
                return Math.max(15, lastPercent);
            }

            private synchronized String statusMessage() {
                long downloadedBytes = 0;
                for (long fileByteCount : fileBytes.values()) {
                    downloadedBytes += fileByteCount;
                }
                return statusMessage(downloadedBytes);
            }

            private String statusMessage(long downloadedBytes) {
                return "Downloaded " + formatBytes(downloadedBytes) + " / " + formatBytes(totalBytes);
            }
        }

        private void sleepBeforeRetry() throws InterruptedException {
            checkCanceled();
            checkPaused();
            Thread.sleep(RETRY_DELAY_MILLIS);
            checkCanceled();
            checkPaused();
        }

        private void downloadToFile(ManifestEntry entry, Path target, DownloadProgress downloadProgress) throws IOException, InterruptedException {
            checkCanceled();
            checkPaused();
            URI uri = config.fileUri(entry.path());
            HttpRequest request = HttpRequest.newBuilder(uri).GET().build();
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                throw new IOException("Failed to download " + uri + " (HTTP " + response.statusCode() + ").");
            }
            try (InputStream in = response.body(); OutputStream out = Files.newOutputStream(target)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                long fileBytes = 0;
                while ((read = in.read(buffer)) != -1) {
                    checkCanceled();
                    checkPaused();
                    out.write(buffer, 0, read);
                    fileBytes += read;
                    downloadProgress.setFileBytes(entry.path(), fileBytes);
                }
            }
        }

        private void applyChanges(
                List<ManifestEntry> downloads,
                Path stageDir,
                Path backupDir,
                Map<String, ManifestEntry> remoteFiles,
                String remoteManifestText,
                ProgressListener progress
        ) throws IOException, InterruptedException {
            List<Path> installed = new ArrayList<>();
            List<Path> backedUpTargets = new ArrayList<>();
            try {
                int total = Math.max(downloads.size(), 1);
                for (int i = 0; i < downloads.size(); i++) {
                    checkCanceled();
                    checkPaused();
                    ManifestEntry entry = downloads.get(i);
                    Path staged = stageDir.resolve(entry.path().replace("/", java.io.File.separator));
                    Path target = resolveInstallPath(entry.path());
                    backupExisting(target, backupDir, backedUpTargets);
                    Files.createDirectories(target.getParent());
                    Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING);
                    installed.add(target);
                    progress.onProgress(new ProgressEvent(
                            "Installed " + entry.path(),
                            65 + ((i + 1) * 25 / total),
                            true,
                            "Installing files"
                    ));
                }

                checkCanceled();
                checkPaused();
                if (config.removeStaleFiles()) {
                    removeStaleFiles(remoteFiles.keySet(), backupDir, backedUpTargets, progress);
                }

                checkCanceled();
                checkPaused();
                Path localManifest = config.installFolder().resolve("manifest.json");
                backupExisting(localManifest, backupDir, backedUpTargets);
                Files.writeString(localManifest, remoteManifestText, StandardCharsets.UTF_8);
                progress.onProgress(new ProgressEvent("Local manifest updated.", 100));
            } catch (IOException | InterruptedException ex) {
                removeNewFiles(installed, backedUpTargets);
                restoreBackups(backupDir, backedUpTargets);
                if (ex instanceof InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw interrupted;
                }
                throw new IOException("Update failed while applying files. Existing files were restored from backup.", ex);
            }
        }

        private void removeStaleFiles(Set<String> remotePaths, Path backupDir, List<Path> backedUpTargets, ProgressListener progress) throws IOException, InterruptedException {
            Path localManifestPath = config.installFolder().resolve("manifest.json");
            if (!Files.isRegularFile(localManifestPath)) {
                return;
            }
            UpdateManifest localManifest = ManifestParser.parse(Files.readString(localManifestPath, StandardCharsets.UTF_8));
            for (ManifestEntry localEntry : localManifest.files()) {
                checkCanceled();
                checkPaused();
                if (!remotePaths.contains(localEntry.path()) && !isManifestFile(localEntry.path())) {
                    Path stale = resolveInstallPath(localEntry.path());
                    if (Files.exists(stale)) {
                        backupExisting(stale, backupDir, backedUpTargets);
                        Files.delete(stale);
                        progress.onProgress(new ProgressEvent("Removed stale file " + localEntry.path(), 95));
                    }
                }
            }
        }

        private void backupExisting(Path target, Path backupDir, List<Path> backedUpTargets) throws IOException {
            if (!Files.exists(target)) {
                return;
            }
            Path relative = config.installFolder().relativize(target);
            Path backupTarget = backupDir.resolve(relative);
            Files.createDirectories(backupTarget.getParent());
            Files.move(target, backupTarget, StandardCopyOption.REPLACE_EXISTING);
            backedUpTargets.add(target);
        }

        private void restoreBackups(Path backupDir, List<Path> backedUpTargets) {
            for (Path target : backedUpTargets) {
                Path backup = backupDir.resolve(config.installFolder().relativize(target));
                try {
                    if (Files.exists(backup)) {
                        Files.createDirectories(target.getParent());
                        Files.move(backup, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException ignored) {
                    System.err.println("Failed to restore backup for " + target);
                }
            }
        }

        private void removeNewFiles(List<Path> installed, List<Path> backedUpTargets) {
            Set<Path> replacedFiles = new HashSet<>(backedUpTargets);
            for (Path target : installed) {
                if (!replacedFiles.contains(target)) {
                    try {
                        Files.deleteIfExists(target);
                    } catch (IOException ignored) {
                        System.err.println("Failed to remove new file during rollback: " + target);
                    }
                }
            }
        }

        private void cleanupOldBackups(ProgressListener progress) throws IOException {
            Path backupsRoot = config.installFolder().resolve(".updater-backup");
            if (!Files.isDirectory(backupsRoot)) {
                return;
            }

            List<Path> backupFolders = new ArrayList<>();
            try (var stream = Files.list(backupsRoot)) {
                stream.filter(Files::isDirectory).forEach(backupFolders::add);
            }
            backupFolders.sort((left, right) -> right.getFileName().toString().compareTo(left.getFileName().toString()));

            int backupFoldersToKeep = config.backupFoldersToKeep();
            for (int i = backupFoldersToKeep; i < backupFolders.size(); i++) {
                deleteRecursively(backupFolders.get(i));
            }
            if (backupFolders.size() > backupFoldersToKeep) {
                progress.onProgress(new ProgressEvent("Old backups cleaned up. Keeping the newest " + backupFoldersToKeep + ".", 100));
            }
        }

        private Path resolveInstallPath(String manifestPath) throws IOException {
            validateRelativePath(manifestPath);
            Path resolved = config.installFolder().resolve(manifestPath.replace("/", java.io.File.separator)).normalize();
            Path installRoot = config.installFolder().toAbsolutePath().normalize();
            Path absoluteResolved = resolved.toAbsolutePath().normalize();
            if (!absoluteResolved.startsWith(installRoot)) {
                throw new IOException("Manifest path escapes install folder: " + manifestPath);
            }
            return resolved;
        }

        private void checkCanceled() throws InterruptedException {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Update canceled.");
            }
        }

        private void checkPaused() throws InterruptedException {
            pauseController.waitIfPaused();
            checkCanceled();
        }
    }

    private static final class ManifestParser {
        private static UpdateManifest parse(String json) {
            Object root = new JsonParser(json).parse();
            Object filesValue;
            if (root instanceof List<?>) {
                filesValue = root;
            } else if (root instanceof Map<?, ?> map) {
                filesValue = map.get("files");
            } else {
                throw new IllegalArgumentException("Manifest root must be an array or an object with a files array.");
            }
            if (!(filesValue instanceof List<?> list)) {
                throw new IllegalArgumentException("Manifest must contain a files array.");
            }

            List<ManifestEntry> files = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> file)) {
                    throw new IllegalArgumentException("Manifest files array contains a non-object entry.");
                }
                String path = stringValue(file, "path");
                long size = longValue(file, "size");
                String sha256 = firstStringValue(file, "sha256", "sha-256", "hash");
                files.add(new ManifestEntry(path, size, sha256));
            }
            return new UpdateManifest(files);
        }

        private static String stringValue(Map<?, ?> map, String key) {
            Object value = map.get(key);
            if (!(value instanceof String text)) {
                throw new IllegalArgumentException("Manifest entry is missing string field: " + key);
            }
            return text;
        }

        private static String firstStringValue(Map<?, ?> map, String... keys) {
            for (String key : keys) {
                Object value = map.get(key);
                if (value instanceof String text) {
                    return text;
                }
            }
            throw new IllegalArgumentException("Manifest entry is missing SHA-256 field.");
        }

        private static long longValue(Map<?, ?> map, String key) {
            Object value = map.get(key);
            if (value instanceof Number number) {
                return number.longValue();
            }
            throw new IllegalArgumentException("Manifest entry is missing numeric field: " + key);
        }
    }

    private static final class JsonParser {
        private final String input;
        private int index;

        private JsonParser(String input) {
            this.input = input;
        }

        private Object parse() {
            Object value = parseValue();
            skipWhitespace();
            if (index != input.length()) {
                throw error("Unexpected trailing content");
            }
            return value;
        }

        private Object parseValue() {
            skipWhitespace();
            if (index >= input.length()) {
                throw error("Unexpected end of JSON");
            }
            char c = input.charAt(index);
            if (c == '{') {
                return parseObject();
            }
            if (c == '[') {
                return parseArray();
            }
            if (c == '"') {
                return parseString();
            }
            if (c == '-' || Character.isDigit(c)) {
                return parseNumber();
            }
            if (consume("true")) {
                return Boolean.TRUE;
            }
            if (consume("false")) {
                return Boolean.FALSE;
            }
            if (consume("null")) {
                return null;
            }
            throw error("Unexpected JSON value");
        }

        private Map<String, Object> parseObject() {
            expect('{');
            Map<String, Object> result = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                index++;
                return result;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                skipWhitespace();
                expect(':');
                result.put(key, parseValue());
                skipWhitespace();
                if (peek('}')) {
                    index++;
                    return result;
                }
                expect(',');
            }
        }

        private List<Object> parseArray() {
            expect('[');
            List<Object> result = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                index++;
                return result;
            }
            while (true) {
                result.add(parseValue());
                skipWhitespace();
                if (peek(']')) {
                    index++;
                    return result;
                }
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder builder = new StringBuilder();
            while (index < input.length()) {
                char c = input.charAt(index++);
                if (c == '"') {
                    return builder.toString();
                }
                if (c == '\\') {
                    if (index >= input.length()) {
                        throw error("Invalid escape sequence");
                    }
                    char escaped = input.charAt(index++);
                    switch (escaped) {
                        case '"' -> builder.append('"');
                        case '\\' -> builder.append('\\');
                        case '/' -> builder.append('/');
                        case 'b' -> builder.append('\b');
                        case 'f' -> builder.append('\f');
                        case 'n' -> builder.append('\n');
                        case 'r' -> builder.append('\r');
                        case 't' -> builder.append('\t');
                        case 'u' -> builder.append((char) Integer.parseInt(readChars(4), 16));
                        default -> throw error("Unsupported escape sequence");
                    }
                } else {
                    builder.append(c);
                }
            }
            throw error("Unterminated string");
        }

        private Number parseNumber() {
            int start = index;
            if (peek('-')) {
                index++;
            }
            while (index < input.length() && Character.isDigit(input.charAt(index))) {
                index++;
            }
            if (index < input.length() && input.charAt(index) == '.') {
                index++;
                while (index < input.length() && Character.isDigit(input.charAt(index))) {
                    index++;
                }
                return Double.parseDouble(input.substring(start, index));
            }
            return Long.parseLong(input.substring(start, index));
        }

        private String readChars(int count) {
            if (index + count > input.length()) {
                throw error("Unexpected end of escape sequence");
            }
            String text = input.substring(index, index + count);
            index += count;
            return text;
        }

        private boolean consume(String token) {
            if (input.startsWith(token, index)) {
                index += token.length();
                return true;
            }
            return false;
        }

        private void skipWhitespace() {
            while (index < input.length() && Character.isWhitespace(input.charAt(index))) {
                index++;
            }
        }

        private boolean peek(char expected) {
            return index < input.length() && input.charAt(index) == expected;
        }

        private void expect(char expected) {
            if (!peek(expected)) {
                throw error("Expected '" + expected + "'");
            }
            index++;
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at JSON offset " + index + ".");
        }
    }

    private static String sha256(Path file) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new DigestInputStream(Files.newInputStream(file), digest)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        byte[] hash = digest.digest();
        StringBuilder builder = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            builder.append(String.format("%02x", b));
        }
        return builder.toString();
    }

    private static void validateRelativePath(String path) {
        String normalized = path.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("Manifest path must be relative: " + path);
        }
        for (String part : normalized.split("/")) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IllegalArgumentException("Manifest path contains an unsafe segment: " + path);
            }
        }
    }

    private static boolean isManifestFile(String path) {
        return path.replace('\\', '/').equalsIgnoreCase("manifest.json");
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double value = bytes;
        String[] units = {"KB", "MB", "GB"};
        int unitIndex = -1;
        do {
            value /= 1024;
            unitIndex++;
        } while (value >= 1024 && unitIndex < units.length - 1);
        return String.format(Locale.ROOT, "%.1f %s", value, units[unitIndex]);
    }

    private static String encodePath(String path) {
        String[] parts = path.replace('\\', '/').split("/");
        List<String> encoded = new ArrayList<>();
        for (String part : parts) {
            if (!part.isEmpty()) {
                encoded.add(URLEncoder.encode(part, StandardCharsets.UTF_8).replace("+", "%20"));
            }
        }
        return String.join("/", encoded);
    }

    private static void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        List<Path> paths = new ArrayList<>();
        try (var stream = Files.walk(root)) {
            stream.forEach(paths::add);
        }
        for (int i = paths.size() - 1; i >= 0; i--) {
            Files.deleteIfExists(paths.get(i));
        }
    }
}
