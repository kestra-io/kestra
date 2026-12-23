package io.kestra.core.notification.model;

import java.time.Instant;
import java.util.Map;

import io.kestra.core.models.HasUID;

import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * A single in-app notification for a user.
 * <p>
 * Notifications are user-global: they are not scoped to a single tenant the way most tenant-aware
 * entities are. {@code tenantId} is kept for deep-linking and for re-checking, at read time, that
 * the user still has access to the tenant the notification originated from.
 * <p>
 * {@code referenceId} is the correlation key producers use to update an existing notification
 * (e.g. an async operation's progress) instead of creating a new one for every event.
 */
@Builder(toBuilder = true)
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class Notification implements HasUID {
    private String id;

    @Nullable
    private String userId;

    @Nullable
    private String tenantId;

    /**
     * The namespace an {@link CoreNotificationType#ASYNC_OPERATION} targets, so that the files it kept in the storage of
     * that namespace are found again when the notification is purged. {@code null} when it targets no namespace.
     */
    @Nullable
    private String namespace;

    @NotNull
    @Builder.Default
    private String type = CoreNotificationType.GENERIC.name();

    /**
     * The {@link AsyncOperationType#name()} of the specific operation this notification reports on,
     * for {@link CoreNotificationType#ASYNC_OPERATION}; {@code null} for every other type. Stored as
     * the plain name rather than the interface itself, for the same reason {@link #type} is — see
     * that field's Javadoc.
     */
    @Nullable
    private String asyncOperationType;

    /**
     * The kind of resource {@link #asyncOperationType} targets, captured at creation time since this
     * module cannot otherwise recover it from the stored name alone. {@code null} for every type but
     * {@link CoreNotificationType#ASYNC_OPERATION}.
     */
    @Nullable
    private AsyncOperationType.ResourceType resourceType;

    @NotNull
    private String title;

    /**
     * Correlation key for updatable notifications (future case ID, async operation ID, ...).
     * {@code null} for one-shot notifications that are never updated.
     */
    @Nullable
    private String referenceId;

    /**
     * Where a click on the notification leads: a Kestra-relative path starting with {@code /} or an
     * absolute {@code http(s)} URL. {@code null} when the notification has no link of its own.
     */
    @Nullable
    private String url;

    /**
     * What an {@link CoreNotificationType#ASYNC_OPERATION} targets, by name, such as the operation and the worker it
     * runs on. {@code null} when there is nothing to show beyond the title.
     */
    @Nullable
    private Map<String, String> details;

    /**
     * After this instant, an item of an {@link CoreNotificationType#ASYNC_OPERATION} still pending will never end, so it
     * reads as failed. {@code null} when the operation does not expire.
     */
    @Nullable
    private Instant expiresAt;

    /**
     * Progress indicators for {@link CoreNotificationType#ASYNC_OPERATION}, {@code null} for every
     * other type. These are <strong>not</strong> persisted: the source of truth is the
     * {@code notification_items} table (see {@link NotificationItem}), one row per targeted
     * resource.
     */
    @Nullable
    private Integer succeededItems;

    @Nullable
    private Integer failedItems;

    @Nullable
    private Integer totalItems;

    @Builder.Default
    private boolean read = false;

    @NotNull
    private Instant createdDate;

    @NotNull
    private Instant updatedDate;

    @Override
    public String uid() {
        return id;
    }

    public boolean isExpiredAt(Instant now) {
        return expiresAt != null && now.isAfter(expiresAt);
    }

    /**
     * The terminal outcome of a progress-tracked notification, or {@code null} while it is still
     * ongoing (see {@link #isOngoing()}) or when it does not track progress at all.
     */
    @Nullable
    public NotificationOutcome getOutcome() {
        if (totalItems == null || Boolean.TRUE.equals(isOngoing())) {
            return null;
        }
        int succeeded = succeededItems != null ? succeededItems : 0;
        int failed = failedItems != null ? failedItems : 0;
        if (failed == 0) {
            return NotificationOutcome.SUCCEEDED;
        }
        if (succeeded == 0) {
            return NotificationOutcome.FAILED;
        }
        return NotificationOutcome.PARTIAL;
    }

    public Boolean isOngoing() {
        if (totalItems == null) {
            return null;
        }
        int succeeded = succeededItems != null ? succeededItems : 0;
        int failed = failedItems != null ? failedItems : 0;
        return totalItems != succeeded + failed;
    }
}
