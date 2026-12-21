package org.example.platform.inbox;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds back messages that arrived before their predecessors and releases them once those have been processed.
 * <p>
 * Each incoming message belongs to an instance of a sequence, identified by the sequence name and the context id
 * read from the payload. If all predecessor types of the message have already been processed in that instance, the
 * message is passed on to its listener at once. Otherwise it is stored in the table {@code buffered_message} and the
 * broker offset is committed: the message is safe in the service's own database, and the consumer can continue with
 * the rest of the partition.
 * <p>
 * After every successful processing, the buffer of the same instance is checked again. Releasing one message may
 * complete the predecessors of another, so release continues until nothing more can be released.
 */
public class SequenceBuffer {

    private static final Logger log = LoggerFactory.getLogger(SequenceBuffer.class);

    private final SequenceDefinitions definitions;
    private final SequenceInstanceRepository instances;
    private final BufferedMessageRepository buffer;
    private final MessageDispatcher dispatcher;
    private final Clock clock;

    public SequenceBuffer(SequenceDefinitions definitions, SequenceInstanceRepository instances,
                          BufferedMessageRepository buffer, MessageDispatcher dispatcher, Clock clock) {
        this.definitions = definitions;
        this.instances = instances;
        this.buffer = buffer;
        this.dispatcher = dispatcher;
        this.clock = clock;
    }

    /**
     * Handles one message received from the broker: processes it now or buffers it.
     */
    public void accept(InboxMessage message) {
        Sequence sequence = definitions.forType(message.type());
        String contextId = sequence.contextIdOf(message.payload());
        SequenceInstance instance = instances.findOrCreate(sequence.name(), contextId, Instant.now(clock));

        if (predecessorsComplete(sequence, instance, message.type())) {
            process(instance, message);
            releaseWaiting(sequence, instance);
        } else {
            buffer.store(instance.id(), message);
            log.debug("Buffered {} for {}/{}: waiting for {}", message.type(), sequence.name(), contextId,
                    sequence.predecessorsOf(message.type()));
        }
    }

    private boolean predecessorsComplete(Sequence sequence, SequenceInstance instance, String type) {
        Set<String> processed = instance.processedTypes();
        return processed.containsAll(sequence.predecessorsOf(type));
    }

    private void process(SequenceInstance instance, InboxMessage message) {
        dispatcher.dispatch(message);
        instance.markProcessed(message.type());
        instances.save(instance);
    }

    /**
     * Releases buffered messages of the instance whose predecessors are now complete, until no further message
     * becomes eligible. Each release runs in a transaction of its own; a failing message stays buffered with the
     * state {@code FAILED} while those released before it remain processed.
     */
    private void releaseWaiting(Sequence sequence, SequenceInstance instance) {
        Deque<BufferedMessage> eligible = new ArrayDeque<>(eligibleFor(sequence, instance));
        while (!eligible.isEmpty()) {
            BufferedMessage next = eligible.poll();
            try {
                buffer.inNewTransaction(() -> {
                    process(instance, next.message());
                    buffer.delete(next.id());
                });
            } catch (RuntimeException e) {
                buffer.markFailed(next.id(), e);
                log.warn("Release of buffered {} failed, left for error handling", next.message().type(), e);
                continue;
            }
            eligible.clear();
            eligible.addAll(eligibleFor(sequence, instance));
        }
    }

    private List<BufferedMessage> eligibleFor(Sequence sequence, SequenceInstance instance) {
        return buffer.findWaiting(instance.id()).stream()
                .filter(waiting -> predecessorsComplete(sequence, instance, waiting.message().type()))
                .toList();
    }
}
