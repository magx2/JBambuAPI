package pl.grzeslowski.jbambuapi.mqtt;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Collections.synchronizedList;
import static tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES;

@Slf4j
public class PrinterWatcher implements ChannelMessageConsumer, AutoCloseable {
    private final ReadWriteLock fullStateLock = new ReentrantReadWriteLock();
    private Report fullState;

    private final JsonMapper jsonMapper = JsonMapper.builder()
            .configureForJackson2()
            .disable(FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
    private final List<StateSubscriber> subscribers = synchronizedList(new LinkedList<>());

    @Override
    public void consume(String topic, byte[] data) {
        if (!topic.endsWith("/report")) {
            return;
        }

        try {
            var delta = jsonMapper.readValue(data, Report.class);
            fullStateLock.writeLock().lock();
            try {
                fullState = fullState != null ? fullState.merge(delta) : delta;
            } finally {
                fullStateLock.writeLock().unlock();
            }
            subscribers.forEach(subscriber -> {
                try {
                    subscriber.newState(delta, fullState);
                } catch (Exception e) {
                    log.warn("Consumer {} could not accept message: {}", subscriber, delta, e);
                }
            });
        } catch (JacksonException e) {
            if (log.isWarnEnabled()) {
                log.warn("Cannot parse JSON: {}", new String(data, UTF_8), e);
            }
        }
    }

    public ReadWriteLock getFullStateLock() {
        fullStateLock.readLock().lock();
        try {
            return fullStateLock;
        } finally {
            fullStateLock.readLock().unlock();
        }
    }

    public void subscribe(StateSubscriber subscriber) {
        subscribers.add(subscriber);
    }

    public boolean unsubscribe(StateSubscriber subscriber) {
        var remove = subscribers.remove(subscriber);
        if (!remove) {
            log.warn("Subscriber {} was not removed! " +
                    "It either was not in the list or equals is not implemented correctly.", subscriber);
        }
        return remove;
    }

    @Override
    public void close() {
        subscribers.clear();
        fullStateLock.writeLock().lock();
        try {
            fullState = null;
        } finally {
            fullStateLock.writeLock().unlock();
        }
    }

    public static interface StateSubscriber {
        void newState(Report delta, Report fullState);
    }
}
