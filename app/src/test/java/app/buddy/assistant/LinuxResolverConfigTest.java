package app.buddy.assistant;

import org.junit.Test;

import java.net.InetAddress;
import java.util.Arrays;

import static org.junit.Assert.*;

public class LinuxResolverConfigTest {
    @Test public void usesActiveNetworkDnsAndFiltersUnusableAddresses() throws Exception {
        String config = Linux.renderResolvConf(Arrays.asList(
                InetAddress.getByName("127.0.0.1"),
                InetAddress.getByName("192.0.2.53"),
                InetAddress.getByName("192.0.2.53"),
                InetAddress.getByName("fe80::1"),
                InetAddress.getByName("2001:4860:4860::8888"),
                InetAddress.getByName("224.0.0.1")));
        assertNotNull(config);
        assertTrue(config.startsWith("nameserver 192.0.2.53\n"));
        assertTrue(config.contains("nameserver 2001:4860:4860:"));
        assertEquals(2, occurrences(config, "nameserver "));
        assertTrue(config.endsWith("options timeout:2 attempts:2\n"));
    }

    @Test public void returnsNoOverrideWhenNetworkHasNoUsableDns() throws Exception {
        assertNull(Linux.renderResolvConf(Arrays.asList(
                InetAddress.getByName("127.0.0.1"),
                InetAddress.getByName("::1"),
                InetAddress.getByName("169.254.1.1"),
                InetAddress.getByName("224.0.0.1"))));
    }

    @Test public void capsResolverListToFourServers() throws Exception {
        String config = Linux.renderResolvConf(Arrays.asList(
                InetAddress.getByName("192.0.2.1"),
                InetAddress.getByName("192.0.2.2"),
                InetAddress.getByName("192.0.2.3"),
                InetAddress.getByName("192.0.2.4"),
                InetAddress.getByName("192.0.2.5")));
        assertNotNull(config);
        assertEquals(4, occurrences(config, "nameserver "));
        assertFalse(config.contains("192.0.2.5"));
    }

    private static int occurrences(String value, String needle) {
        int count = 0;
        int offset = 0;
        while ((offset = value.indexOf(needle, offset)) >= 0) {
            count++;
            offset += needle.length();
        }
        return count;
    }
}
