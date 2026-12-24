package beyou.beyouapp.backend.security.ratelimit;

import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import com.github.benmanes.caffeine.cache.Cache;

import io.github.bucket4j.Bucket;
import lombok.RequiredArgsConstructor;

/**
 * Spends one submission of the feedback bucket for feedback that does not come through
 * {@code POST /feedback}: an outside agent's tool call. An agent that got the idea to file fifty
 * reports would otherwise be bounded by the MCP bucket alone. Same cache and same key as the
 * filter, like {@link NotebookAiQuota}; with rate limiting off nothing is spent.
 */
@Component
@RequiredArgsConstructor
public class FeedbackQuota {

    private final ObjectProvider<Cache<String, Bucket>> rateLimitCache;

    public boolean trySpend(UUID userId) {
        Cache<String, Bucket> buckets = rateLimitCache.getIfAvailable();
        if (buckets == null) {
            return true;
        }
        return buckets.get("feedback:" + userId, k -> RateLimitConfig.createFeedbackBucket()).tryConsume(1);
    }
}
