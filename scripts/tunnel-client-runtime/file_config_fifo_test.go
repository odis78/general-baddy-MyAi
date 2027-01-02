//go:build linux
// +build linux

package runtimeconfig

import (
	"fmt"
	"os"
	"path/filepath"
	"syscall"
	"testing"
	"time"
)

// The Android launcher invokes "run --config", so this exercises the exact
// profile path used for all three one-shot credential FIFOs in production.
func TestBuddyFileConfigResolvesAllOneShotCredentialFIFOs(t *testing.T) {
	dir := t.TempDir()
	values := []struct {
		name  string
		value string
	}{
		{name: "control-plane-api-key", value: "fifo-profile-probe-secret"},
		{name: "buddy-auth-header", value: "Bearer buddy-profile-probe-token"},
		{name: "buddy-discovery-auth-header", value: "Bearer buddy-discovery-probe-token"},
	}
	paths := make(map[string]string, len(values))
	for _, item := range values {
		path := filepath.Join(dir, item.name)
		if err := syscall.Mkfifo(path, 0600); err != nil {
			t.Fatalf("create FIFO %s: %v", item.name, err)
		}
		paths[item.name] = path
	}

	profile := filepath.Join(dir, "buddy.yaml")
	yaml := fmt.Sprintf(
		"config_version: 1\ncontrol_plane:\n  tunnel_id: tunnel_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\n  api_key: %q\nmcp:\n  server_urls:\n    - channel: main\n      url: https://mcp.example/mcp\n  extra_headers:\n    Authorization: %q\n  discovery_extra_headers:\n    Authorization: %q\n",
		"file:"+paths["control-plane-api-key"],
		"file:"+paths["buddy-auth-header"],
		"file:"+paths["buddy-discovery-auth-header"],
	)
	if err := os.WriteFile(profile, []byte(yaml), 0600); err != nil {
		t.Fatalf("write profile: %v", err)
	}

	type loadResult struct {
		cfg *Config
		err error
	}
	loaded := make(chan loadResult, 1)
	go func() {
		cfg, err := Load([]string{"--config", profile}, FlavorRuntime, lookupEnvMap(map[string]string{}))
		loaded <- loadResult{cfg: cfg, err: err}
	}()

	type writeResult struct {
		name string
		err  error
	}
	writes := make(chan writeResult, len(values))
	for _, item := range values {
		item := item
		go func() {
			writes <- writeResult{name: item.name, err: writeFIFOWhenOpened(paths[item.name], item.value)}
		}()
	}

	select {
	case result := <-loaded:
		if result.err != nil {
			t.Fatalf("load file profile with one-shot FIFOs: %v", result.err)
		}
		if result.cfg == nil || result.cfg.ControlPlane.APIKey != "fifo-profile-probe-secret" {
			t.Fatal("file profile did not resolve the control-plane FIFO")
		}
		if result.cfg.MCP.ExtraHeaders["Authorization"] != "Bearer buddy-profile-probe-token" {
			t.Fatal("file profile did not resolve the MCP authorization FIFO")
		}
		if result.cfg.MCP.DiscoveryExtraHeaders["Authorization"] != "Bearer buddy-discovery-probe-token" {
			t.Fatal("file profile did not resolve the MCP discovery authorization FIFO")
		}
	case <-time.After(6 * time.Second):
		t.Fatal("file profile load blocked; possible second open of a one-shot FIFO")
	}

	for range values {
		select {
		case result := <-writes:
			if result.err != nil {
				t.Fatalf("write FIFO %s: %v", result.name, result.err)
			}
		case <-time.After(1 * time.Second):
			t.Fatal("credential FIFO writer did not finish")
		}
	}
}

func writeFIFOWhenOpened(path, value string) error {
	deadline := time.Now().Add(5 * time.Second)
	for {
		fd, err := syscall.Open(path, syscall.O_WRONLY|syscall.O_NONBLOCK, 0)
		if err == nil {
			file := os.NewFile(uintptr(fd), path)
			_, writeErr := file.Write([]byte(value))
			closeErr := file.Close()
			if writeErr != nil {
				return writeErr
			}
			return closeErr
		}
		if err != syscall.ENXIO {
			return err
		}
		if time.Now().After(deadline) {
			return fmt.Errorf("config loader did not open FIFO")
		}
		time.Sleep(10 * time.Millisecond)
	}
}
