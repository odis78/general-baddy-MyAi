package app.buddy.assistant.gt;

/** Exact internal Tunnel Client executable/profile identity; never trusts a PID alone. */
public final class TunnelProfileIdentity {
    private TunnelProfileIdentity() { }

    public static boolean matches(String executablePath, String nulSeparatedCommandLine,
                                  String expectedExecutable, String expectedConfig, String configFlag) {
        if (!safeAbsolute(executablePath) || !safeAbsolute(expectedExecutable)
                || !safeAbsolute(expectedConfig) || nulSeparatedCommandLine == null
                || !("--config".equals(configFlag) || "--profile-file".equals(configFlag))) return false;
        if (executablePath.endsWith(" (deleted)") || !normalize(executablePath).equals(normalize(expectedExecutable))) return false;
        String[] args = nulSeparatedCommandLine.split(String.valueOf((char) 0), -1);
        if (args.length < 3 || !"run".equals(args[1])) return false;
        String expected = normalize(expectedConfig);
        for (int i = 0; i < args.length; i++) {
            if (configFlag.equals(args[i]) && i + 1 < args.length && expected.equals(normalize(args[i + 1]))) return true;
            if (args[i].startsWith(configFlag + "=")
                    && expected.equals(normalize(args[i].substring(configFlag.length() + 1)))) return true;
        }
        return false;
    }

    private static boolean safeAbsolute(String value) {
        return value != null && value.startsWith("/") && !value.contains("..")
                && value.indexOf('\n') < 0 && value.indexOf('\r') < 0;
    }
    private static String normalize(String value) {
        return value.replace("/data/user/0/", "/data/data/");
    }
}
