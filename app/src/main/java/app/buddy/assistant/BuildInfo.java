package app.buddy.assistant;

/** Single source of the app version; read by build.sh and app/build.gradle.kts. */
final class BuildInfo {
    static final String VERSION = "2.7.17";
    static final int VERSION_CODE = 440;

    private BuildInfo() {
    }
}
