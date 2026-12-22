package internal

import (
	"context"
	"encoding/json"
	"net/http"
	"sync/atomic"
	"testing"

	"github.com/modelcontextprotocol/go-sdk/jsonrpc"
	"github.com/stretchr/testify/require"

	"github.com/openai/tunnel-client/pkg/config"
	"github.com/openai/tunnel-client/pkg/controlplane"
	"github.com/openai/tunnel-client/pkg/tunnelctx"
	"github.com/openai/tunnel-client/pkg/types"
)

func TestTunnelServiceClientPostResponseWithDisposition(t *testing.T) {
	t.Parallel()

	tests := []struct {
		name       string
		statusCode int
		want       controlplane.DeliveryDisposition
	}{
		{name: "accepted", statusCode: http.StatusOK, want: controlplane.DeliveryDispositionAccepted},
		{name: "already fulfilled or unknown", statusCode: http.StatusNotFound, want: controlplane.DeliveryDispositionAlreadyFulfilledOrUnknown},
	}

	for _, tt := range tests {
		tt := tt
		t.Run(tt.name, func(t *testing.T) {
			t.Parallel()

			var requests atomic.Int32
			server := newHTTPTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
				requests.Add(1)
				w.WriteHeader(tt.statusCode)
			}))
			client, err := NewTunnelServiceClient(context.Background(), &config.ControlPlaneConfig{
				BaseURL:  mustParseURL(t, server.URL),
				TunnelID: types.TunnelID("cli-tunnel"),
				APIKey:   "test-api-key",
			}, nil, newDiscardLogger(), &config.LoggingConfig{}, testMeterProvider)
			require.NoError(t, err)

			rawResponse := encodeResponse(t, &jsonrpc.Response{Result: json.RawMessage("{\"ok\":true}")})
			response := types.NewTunnelResponse(types.DefaultChannel, rawResponse, http.StatusOK, nil)
			ctx := tunnelctx.ContextWithShardToken(context.Background(), "shard-disposition")
			ctx = tunnelctx.ContextWithChannel(ctx, types.DefaultChannel)

			_, got, err := client.PostResponseWithDisposition(ctx, types.RequestID("request-disposition"), response)
			require.NoError(t, err)
			require.Equal(t, tt.want, got)
			require.EqualValues(t, 1, requests.Load(), "disposition reporting must use one HTTP POST")
		})
	}
}

func TestTunnelServiceClientPostResponseCompatibilityWrapperPostsOnce(t *testing.T) {
	t.Parallel()

	var requests atomic.Int32
	server := newHTTPTestServer(t, http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		requests.Add(1)
		w.WriteHeader(http.StatusOK)
	}))
	client, err := NewTunnelServiceClient(context.Background(), &config.ControlPlaneConfig{
		BaseURL:  mustParseURL(t, server.URL),
		TunnelID: types.TunnelID("cli-tunnel"),
		APIKey:   "test-api-key",
	}, nil, newDiscardLogger(), &config.LoggingConfig{}, testMeterProvider)
	require.NoError(t, err)

	rawResponse := encodeResponse(t, &jsonrpc.Response{Result: json.RawMessage("{\"ok\":true}")})
	response := types.NewTunnelResponse(types.DefaultChannel, rawResponse, http.StatusOK, nil)
	ctx := tunnelctx.ContextWithShardToken(context.Background(), "shard-compatibility")
	ctx = tunnelctx.ContextWithChannel(ctx, types.DefaultChannel)

	_, err = client.PostResponse(ctx, types.RequestID("request-compatibility"), response)
	require.NoError(t, err)
	require.EqualValues(t, 1, requests.Load(), "compatibility wrapper must not issue a second POST")
}
