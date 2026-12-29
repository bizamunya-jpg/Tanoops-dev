package co.tano.tanoops.ui.wizard;

/**
 * The ten wizard pages, in order (see FINAL_PROJECT.md §6.2).
 */
enum Page {
    SERVER("Server", "ServerPageView.fxml"),
    CHECK("Check", "CheckPageView.fxml"),
    PREPARE("Prepare", "PreparePageView.fxml"),
    APP("App", "AppPageView.fxml"),
    ENVIRONMENTS("Environments", "EnvironmentsPageView.fxml"),
    VALUES("Values", "ValuesPageView.fxml"),
    DEPLOY("Deploy", "DeployPageView.fxml"),
    HTTPS("HTTPS", "HttpsPageView.fxml"),
    WATCHER("Watcher", "WatcherPageView.fxml"),
    DONE("Done", "DonePageView.fxml");

    final String title;
    final String fxml;

    Page(String title, String fxml) {
        this.title = title;
        this.fxml = fxml;
    }

    /** Pages that cannot be visited again once the server is prepared. */
    boolean beforeLockdown() {
        return ordinal() <= PREPARE.ordinal();
    }
}
