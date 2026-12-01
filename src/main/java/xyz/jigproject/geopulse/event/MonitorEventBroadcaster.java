package xyz.jigproject.geopulse.event;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import xyz.jigproject.geopulse.sse.SseEmitterRegistry;

@Component
public class MonitorEventBroadcaster {

    private final SseEmitterRegistry sseRegistry;

    public MonitorEventBroadcaster(SseEmitterRegistry sseRegistry) {
        this.sseRegistry = sseRegistry;
    }

    public static class NetworkStreamEvent {
        private final String eventName;
        private final Object payload;

        public NetworkStreamEvent(String eventName, Object payload) {
            this.eventName = eventName;
            this.payload = payload;
        }

        public String getEventName() { return eventName; }
        public Object getPayload() { return payload; }
    }

    @EventListener
    public void onNetworkStreamEvent(NetworkStreamEvent event) {
        sseRegistry.broadcast(event.getEventName(), event.getPayload());
    }
}
