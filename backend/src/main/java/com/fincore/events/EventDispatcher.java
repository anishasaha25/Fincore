package com.fincore.events;

import java.util.List;
import org.springframework.stereotype.Component;

/** Routes one event to every handler that accepts its type. Used by both delivery modes. */
@Component
public class EventDispatcher {
    private final List<EventHandler> handlers;

    public EventDispatcher(List<EventHandler> handlers) { this.handlers = handlers; }

    public void dispatch(EventEnvelope e) {
        for (EventHandler h : handlers) {
            if (h.accepts(e.type())) h.handle(e);
        }
    }
}
