package app.buddy.assistant;

import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public final class LinuxDroidMcpRootsTest {
    @Test public void bindsOnlyDedicatedBuddyShareAndSharedStorageIntoStableVirtualRoot() throws Exception {
        File base = Files.createTempDirectory("droidmcp-roots").toFile();
        File buddy = new File(base, "buddy-share");
        File shared = new File(base, "shared-storage");
        assertTrue(buddy.mkdir());
        assertTrue(shared.mkdir());
        try {
            List<String> args = new ArrayList<>(Arrays.asList("proot", "-r", "/rootfs", "-w", "/root/droidmcp-root", "node"));
            Linux.addDroidMcpRootBinds(args, buddy, shared);
            assertTrue(args.contains(buddy.getAbsolutePath() + ":/root/droidmcp-root/buddy"));
            assertTrue(args.contains(shared.getAbsolutePath() + ":/root/droidmcp-root/shared"));
            assertTrue(args.contains("-w"));
            assertTrue(args.contains("/root/droidmcp-root"));
            assertFalse(args.toString().contains(new File(base, "runtime").getAbsolutePath()));
        } finally {
            buddy.delete();
            shared.delete();
            base.delete();
        }
    }

    @Test public void refusesMissingOrNonDirectoryRoots() throws Exception {
        File base = Files.createTempDirectory("droidmcp-invalid-roots").toFile();
        File buddy = new File(base, "buddy");
        File shared = new File(base, "shared");
        assertTrue(buddy.mkdir());
        try {
            List<String> args = new ArrayList<>(Arrays.asList("proot", "-w", "/root/droidmcp-root", "node"));
            try {
                Linux.addDroidMcpRootBinds(args, buddy, shared);
                fail("missing shared root must be rejected");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("roots must exist"));
            }
        } finally {
            buddy.delete();
            base.delete();
        }
    }

    @Test public void refusesArgumentsWithoutWorkingDirectoryFlag() throws Exception {
        File base = Files.createTempDirectory("droidmcp-no-w").toFile();
        File buddy = new File(base, "buddy");
        File shared = new File(base, "shared");
        assertTrue(buddy.mkdir());
        assertTrue(shared.mkdir());
        try {
            try {
                Linux.addDroidMcpRootBinds(new ArrayList<>(Arrays.asList("proot", "node")), buddy, shared);
                fail("missing -w must be rejected");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("working directory"));
            }
        } finally {
            buddy.delete();
            shared.delete();
            base.delete();
        }
    }
}
