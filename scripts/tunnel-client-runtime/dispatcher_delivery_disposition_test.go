package dispatcherinternal

import (
    "context"
    "encoding/json"
    "net/http"
    "testing"

    "github.com/stretchr/testify/require"

    "github.com/openai/tunnel-client/pkg/controlplane"
    "github.com/openai/tunnel-client/pkg/types"
)

type buddyDispositionTestResponder struct {
    legacyCalls int
    dispositionCalls int
    disposition controlplane.DeliveryDisposition
}

func (r *buddyDispositionTestResponder) PostResponse(_ context.Context, _ types.RequestID, _ *types.TunnelResponse) (types.TunnelServiceRequestID, error) {
    r.legacyCalls++
    return "legacy-request", nil
}

func (r *buddyDispositionTestResponder) PostResponseWithDisposition(_ context.Context, _ types.RequestID, _ *types.TunnelResponse) (types.TunnelServiceRequestID, controlplane.DeliveryDisposition, error) {
    r.dispositionCalls++
    return "disposition-request", r.disposition, nil
}

func TestPostTunnelResponseWithDispositionUsesOptionalInterfaceForMainAndREAJSONRPC(t *testing.T) {
    t.Parallel()
    tests := []struct {
        name string
        channel types.Channel
    }{
        {name: "main channel JSON-RPC", channel: types.DefaultChannel},
        {name: "REA channel JSON-RPC", channel: types.Channel("rea")},
    }
    for _, test := range tests {
        test := test
        t.Run(test.name, func(t *testing.T) {
            t.Parallel()
            responder := &buddyDispositionTestResponder{disposition: controlplane.DeliveryDispositionAccepted}
            processor := &mcpProcessor{tunnelResponder: responder}
            response := types.NewTunnelResponse(test.channel,
                json.RawMessage(`{"jsonrpc":"2.0","id":"1","result":{}}`), http.StatusOK, nil)

            post := processor.postTunnelResponseWithDisposition(context.Background(), "request", response)

            require.NoError(t, post.err)
            require.Equal(t, types.TunnelServiceRequestID("disposition-request"), post.tunnelServiceRequestID)
            require.Equal(t, controlplane.DeliveryDispositionAccepted, post.deliveryDisposition)
            require.Equal(t, 1, responder.dispositionCalls)
            require.Zero(t, responder.legacyCalls)
        })
    }
}

func TestPostTunnelResponseWithDispositionKeepsLegacyForOtherChannelsAndAcknowledgements(t *testing.T) {
    t.Parallel()
    tests := []struct {
        name string
        response *types.TunnelResponse
    }{
        {
            name: "harpoon JSON-RPC",
            response: types.NewTunnelResponse(types.ChannelHarpoon,
                json.RawMessage(`{"jsonrpc":"2.0","id":"1","result":{}}`), http.StatusOK, nil),
        },
        {
            name: "REA notification acknowledgement",
            response: types.NewNotificationAck(types.Channel("rea"), http.StatusNoContent, nil),
        },
    }
    for _, test := range tests {
        test := test
        t.Run(test.name, func(t *testing.T) {
            t.Parallel()
            responder := &buddyDispositionTestResponder{disposition: controlplane.DeliveryDispositionAccepted}
            processor := &mcpProcessor{tunnelResponder: responder}
            post := processor.postTunnelResponseWithDisposition(context.Background(), "request-legacy", test.response)
            require.NoError(t, post.err)
            require.Equal(t, types.TunnelServiceRequestID("legacy-request"), post.tunnelServiceRequestID)
            require.Zero(t, post.deliveryDisposition)
            require.Equal(t, 1, responder.legacyCalls)
            require.Zero(t, responder.dispositionCalls)
        })
    }
}
