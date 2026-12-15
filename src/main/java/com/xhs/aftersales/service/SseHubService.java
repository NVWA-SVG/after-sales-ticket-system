package com.xhs.aftersales.service;

import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Service
public class SseHubService {

    private final ConcurrentHashMap<Long, List<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public SseEmitter register(Long ticketId) {
        SseEmitter emitter = new SseEmitter(120_000L);
        emitters.computeIfAbsent(ticketId, k -> new CopyOnWriteArrayList<>()).add(emitter);
        emitter.onCompletion(() -> remove(ticketId, emitter));
        emitter.onTimeout(() -> remove(ticketId, emitter));
        emitter.onError(e -> remove(ticketId, emitter));
        return emitter;
    }

    public void push(Long ticketId, String eventName, Object payload) {
        List<SseEmitter> list = emitters.get(ticketId);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event().name(eventName).data(payload));
            } catch (IOException e) {
                remove(ticketId, emitter);
            }
        }
    }

    public void pushStep(Long ticketId, String step, String message) {
        push(ticketId, "step", Map.of("step", step, "message", message));
    }

    public void pushTypewriter(Long ticketId, String fullText) {
        if (fullText == null || fullText.isEmpty()) {
            return;
        }
        List<SseEmitter> list = emitters.get(ticketId);
        if (list == null || list.isEmpty()) {
            return;
        }
        int chunkSize = 8;
        for (int i = 0; i < fullText.length(); i += chunkSize) {
            int end = Math.min(i + chunkSize, fullText.length());
            String chunk = fullText.substring(i, end);
            push(ticketId, "token", Map.of("chunk", chunk, "done", end == fullText.length()));
            try {
                Thread.sleep(15);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    public void complete(Long ticketId) {
        List<SseEmitter> list = emitters.remove(ticketId);
        if (list != null) {
            for (SseEmitter emitter : list) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                }
            }
        }
    }

    public void clearAll() {
        for (Long ticketId : emitters.keySet()) {
            complete(ticketId);
        }
        emitters.clear();
    }

    private void remove(Long ticketId, SseEmitter emitter) {
        List<SseEmitter> list = emitters.get(ticketId);
        if (list != null) {
            list.remove(emitter);
        }
    }
}
