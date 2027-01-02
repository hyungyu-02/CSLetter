package dev.csletter.common;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.Flow;
import java.util.function.Supplier;

/** 전체 본문을 무제한 메모리에 넣기 전에 제한합니다. */
public final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
    private final int limit;
    private final Supplier<? extends RuntimeException> overflow;
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final CompletableFuture<byte[]> result = new CompletableFuture<>();
    private Flow.Subscription subscription;

    public BoundedBody(int limit, Supplier<? extends RuntimeException> overflow) {
        if (limit < 1) throw new IllegalArgumentException("Response limit must be positive");
        this.limit = limit;
        this.overflow = java.util.Objects.requireNonNull(overflow);
    }

    public CompletionStage<byte[]> getBody() {
        return result;
    }

    public void onSubscribe(Flow.Subscription subscription) {
        this.subscription = subscription;
        subscription.request(1);
    }

    public void onNext(List<ByteBuffer> buffers) {
        for (var buffer : buffers) {
            if (buffer.remaining() > limit - bytes.size()) {
                subscription.cancel();
                result.completeExceptionally(overflow.get());
                return;
            }
            byte[] part = new byte[buffer.remaining()];
            buffer.get(part);
            bytes.writeBytes(part);
        }
        subscription.request(1);
    }

    public void onError(Throwable error) {
        result.completeExceptionally(error);
    }

    public void onComplete() {
        result.complete(bytes.toByteArray());
    }
}
