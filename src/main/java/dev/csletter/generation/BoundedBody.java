package dev.csletter.generation;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** 전체 본문을 무제한 메모리에 넣기 전에 제한합니다. */
final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
    private final int limit;
    private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
    private final CompletableFuture<byte[]> result=new CompletableFuture<>();
    private Flow.Subscription subscription;
    BoundedBody(int limit){this.limit=limit;}
    public CompletionStage<byte[]> getBody(){return result;}
    public void onSubscribe(Flow.Subscription subscription){this.subscription=subscription;subscription.request(1);}
    public void onNext(List<ByteBuffer> buffers){
        for(var buffer:buffers){
            if(buffer.remaining()>limit-bytes.size()){subscription.cancel();result.completeExceptionally(new GenerationFailure("LLM_RESPONSE_TOO_LARGE",true));return;}
            byte[] part=new byte[buffer.remaining()];buffer.get(part);bytes.writeBytes(part);
        }
        subscription.request(1);
    }
    public void onError(Throwable error){result.completeExceptionally(error);}
    public void onComplete(){result.complete(bytes.toByteArray());}
}
