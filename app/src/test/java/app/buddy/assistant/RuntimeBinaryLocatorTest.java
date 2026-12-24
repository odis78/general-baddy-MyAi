package app.buddy.assistant;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public final class RuntimeBinaryLocatorTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void verifyAcceptsTheExactSha256() throws Exception {
        File payload = writePayload();
        String expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        assertEquals(expected, RuntimeBinaryLocator.verify(payload, expected));
    }

    @Test public void verifyRejectsAMismatchedSha256() throws Exception {
        try {
            RuntimeBinaryLocator.verify(writePayload(),
                    "0000000000000000000000000000000000000000000000000000000000000000");
            fail("A mismatched runtime digest must be rejected");
        } catch (IOException expected) {
            assertEquals("Tunnel Client runtime SHA-256 mismatch", expected.getMessage());
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void verifyRejectsMalformedExpectedDigest() throws Exception {
        RuntimeBinaryLocator.verify(writePayload(), "not-a-sha256");
    }

    private File writePayload() throws IOException {
        File payload = temporary.newFile("runtime-payload");
        try (FileOutputStream output = new FileOutputStream(payload)) {
            output.write("abc".getBytes(StandardCharsets.UTF_8));
        }
        return payload;
    }
}
