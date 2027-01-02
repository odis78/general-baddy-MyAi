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

// The Android launcher invokes "run --config", so this is the file-profile path
// used in production, not the direct --control-plane.api-key flag helper.
func TestBuddyFileConfigSecretReferenceReadsOneShotFIFO(t *testing.T) {
	dir := t.TempDir()
	fifo := filepath.Join(dir, "control-plane-api-key")
	if err := syscall.Mkfifo(fifo, 0600); err != nil {
		t.Fatalf("create FIFO: %v", err)
	}
	profile := filepath.Join(dir, "buddy.yaml")
	yaml := fmt.Sprintf("config_version: 1\ncontrol_plane:\n  tunnel_id: tunnel_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\n  api_key: %q\nmcp:\n  server_urls:\n    - channel: main\n      url: https://mcp.example/mcp\n", "file:"+fifo)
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

	writerDone := make(chan error, 1)
	go func() {
		deadline := time.Now().Add(4 * time.Second)
		for {
			fd, err := syscall.Open(fifo, syscall.O_WRONLY|syscall.O_NONBLOCK, 0)
			if err == nil {
				file := os.NewFile(uintptr(fd), fifo)
				_, writeErr := file.Write([]byte("fifo-profile-probe-secret"))
				closeErr := file.Close()
				if writeErr != nil {
					writerDone <- writeErr
				} else {
					writerDone <- closeErr
				}
				return
			}
			if err != syscall.ENXIO {
				writerDone <- err
				return
			}
			if time.Now().After(deadline) {
				writerDone <- fmt.Errorf("config loader did not open the FIFO")
				return
			}
			time.Sleep(10 * time.Millisecond)
		}
	}()

	select {
	case result := <-loaded:
		if result.err != nil {
			t.Fatalf("load file profile with one-shot FIFO: %v", result.err)
		}
		if result.cfg == nil || result.cfg.ControlPlane.APIKey != "fifo-profile-probe-secret" {
			t.Fatalf("file profile did not resolve the FIFO secret")
		}
	case <-time.After(5 * time.Second):
		t.Fatal("file profile load blocked; possible second open of the one-shot FIFO")
	}
	select {
	case err := <-writerDone:
		if err != nil {
			t.Fatalf("write FIFO: %v", err)
		}
	case <-time.After(1 * time.Second):
		t.Fatal("FIFO writer did not finish")
	}
}
