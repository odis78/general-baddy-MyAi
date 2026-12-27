package app.buddy.assistant;

import org.junit.Test;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import static org.junit.Assert.*;

public class BuddyRegressionFixesTest {
    @Test public void cachedReadyRequiresAllLiveEvidence() {
        app.jiti.controlcenter.core.RuntimeSnapshot ready = new app.jiti.controlcenter.core.RuntimeSnapshot(
                "droidmcp", app.jiti.controlcenter.core.ComponentStatus.READY, 1000L, 12345, 0, 0, "previously ready");
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(ready, false, true, true, true));
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(ready, true, false, true, true));
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(ready, true, true, false, true));
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(ready, true, true, true, false));
        assertTrue(JitiRuntimeController.isCachedReadySnapshotTrusted(ready, true, true, true, true));
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(null, true, true, true, true));
        app.jiti.controlcenter.core.RuntimeSnapshot notReady = new app.jiti.controlcenter.core.RuntimeSnapshot(
                "droidmcp", app.jiti.controlcenter.core.ComponentStatus.NOT_READY, 1000L, 12345, 1, 0, "not ready");
        assertFalse(JitiRuntimeController.isCachedReadySnapshotTrusted(notReady, true, true, true, true));
    }

    @Test public void physicalPhoneScreenRequiresExplicitUserTarget() throws Exception {
        for (String action : Arrays.asList("read_screen","screenshot","tap","long_press","swipe","open_url",
                "wait_for","collect","find","scroll","open_app","do_steps","type_text","press","point_out","routine")) {
            assertTrue(action, Tools.usesUserScreen(action, new JSONObject().put("screen", "user")));
        }
        assertTrue(Tools.usesUserScreen("scroll", new JSONObject().put("screen", "USER")));
        assertFalse(Tools.usesUserScreen("tap", new JSONObject()));
        assertFalse(Tools.usesUserScreen("tap", new JSONObject().put("screen", "own")));
        assertFalse(Tools.usesUserScreen("phone_shell", new JSONObject().put("screen", "user")));
        assertFalse(Tools.usesUserScreen("confirm", new JSONObject().put("screen", "user")));
        assertFalse(Tools.usesUserScreen("tap", null));
        assertFalse(Tools.usesUserScreen(null, new JSONObject().put("screen", "user")));
    }

    @Test public void droidMcpBindsOnlyDedicatedBuddyShareAndSharedStorage() throws Exception {
        File base = Files.createTempDirectory("droidmcp-roots").toFile();
        File buddy = new File(base, "buddy-share"), shared = new File(base, "shared-storage");
        assertTrue(buddy.mkdir()); assertTrue(shared.mkdir());
        try {
            List<String> args = new ArrayList<>(Arrays.asList("proot","-r","/rootfs","-w","/root/droidmcp-root","node"));
            Linux.addDroidMcpRootBinds(args, buddy, shared);
            assertTrue(args.contains(buddy.getAbsolutePath()+":/root/droidmcp-root/buddy"));
            assertTrue(args.contains(shared.getAbsolutePath()+":/root/droidmcp-root/shared"));
            assertTrue(args.contains("-w")); assertTrue(args.contains("/root/droidmcp-root"));
            assertFalse(args.toString().contains(new File(base,"runtime").getAbsolutePath()));
        } finally { buddy.delete(); shared.delete(); base.delete(); }
    }

    @Test public void droidMcpRejectsMissingRootsAndMissingWorkingDirectoryFlag() throws Exception {
        File base = Files.createTempDirectory("droidmcp-invalid-roots").toFile();
        File buddy = new File(base,"buddy"), shared = new File(base,"shared");
        assertTrue(buddy.mkdir());
        try {
            try { Linux.addDroidMcpRootBinds(new ArrayList<>(Arrays.asList("proot","-w","/root/droidmcp-root","node")),buddy,shared); fail("missing root accepted"); }
            catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("roots must exist")); }
            assertTrue(shared.mkdir());
            try { Linux.addDroidMcpRootBinds(new ArrayList<>(Arrays.asList("proot","node")),buddy,shared); fail("missing -w accepted"); }
            catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("working directory")); }
        } finally { buddy.delete(); shared.delete(); base.delete(); }
    }

    private static String run(File directory, String... command) throws Exception {
        Process process = new ProcessBuilder(command).directory(directory).redirectErrorStream(true).start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = process.getInputStream().read(buffer)) != -1) output.write(buffer, 0, count);
        int exit = process.waitFor();
        String result = new String(output.toByteArray(), StandardCharsets.UTF_8);
        assertEquals(result, 0, exit);
        return result;
    }

    @Test public void reaRecoveryUsesGitTransferToNormalizeExternalPackLinks() throws Exception {
        Path temp = Files.createTempDirectory("rea-pack-copy"), repo = temp.resolve("repo");
        Path externalPack = temp.resolve("external.pack"), copied = temp.resolve("copied");
        Files.createDirectories(repo);
        try {
            run(repo.toFile(),"git","init");
            run(repo.toFile(),"git","config","user.email","test@example.invalid");
            run(repo.toFile(),"git","config","user.name","Test");
            Files.write(repo.resolve("payload.txt"),"packed repository payload".getBytes(StandardCharsets.UTF_8));
            run(repo.toFile(),"git","add","payload.txt");
            run(repo.toFile(),"git","commit","-m","fixture");
            run(repo.toFile(),"git","gc","--aggressive","--prune=now");
            Path pack;
            try(Stream<Path> packFiles=Files.list(repo.resolve(".git/objects/pack"))) {
                pack=packFiles.filter(p->p.toString().endsWith(".pack")).findFirst().orElseThrow(() -> new AssertionError("git pack file not found"));
            }
            Files.move(pack,externalPack);
            Files.createSymbolicLink(pack,externalPack.toAbsolutePath());
            run(repo.toFile(),"git","fsck","--full");
            run(temp.toFile(),"git","clone","--no-hardlinks","--no-local",repo.toString(),copied.toString());
            Files.delete(externalPack);
            try(Stream<Path> entries=Files.walk(copied)) {
                assertFalse("normalized checkout must contain no symlinks",entries.anyMatch(Files::isSymbolicLink));
            }
            run(copied.toFile(),"git","fsck","--full");
            assertEquals(run(copied.toFile(),"git","rev-parse","HEAD").trim(),run(repo.toFile(),"git","rev-parse","HEAD").trim());
        } finally {
            try(Stream<Path> walk=Files.walk(temp)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(Exception ignored){}});
            }
        }
    }

    @Test public void reaRecoveryCommandPassesPosixSyntaxAndNeverMovesLinkedStage() throws Exception {
        String command=ReaRuntimeInstaller.buildSourceCheckoutRecoveryCommand();
        Process process=new ProcessBuilder("sh","-n").start();
        try(OutputStream stdin=process.getOutputStream()) { stdin.write(command.getBytes(StandardCharsets.UTF_8)); }
        assertEquals("Generated recovery command must pass sh -n",0,process.waitFor());
        assertTrue(command.contains("git clone --no-hardlinks --no-local"));
        assertTrue(command.contains("find \"$normalized\" -type l"));
        assertTrue(command.contains("git -C \"$stage/rea-source\" fsck --full"));
        assertTrue(command.contains("git -C \"$normalized\" fsck --full"));
        assertFalse(command.contains("cp -RL"));
        assertFalse(command.contains("mv \"$stage/rea-source\" /root/rea-source"));
    }
}
