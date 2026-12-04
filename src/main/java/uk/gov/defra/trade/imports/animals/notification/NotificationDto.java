package uk.gov.defra.trade.imports.animals.notification;

import java.util.List;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;
import org.bson.Document;

/**
 * Inbound request shape: the {@code notification} member of {@link SaveNotificationDto}. Create
 * reads its category; replace ignores it.
 */
@Data
@SuperBuilder(toBuilder = true)
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
public class NotificationDto extends NotificationBase {

    private String referenceNumber;

    private NotificationStatus status;

    private NotificationCategory category;

    private Long concurrencyToken;

    /** Opaque obligation-fulfilment payload — persisted byte-faithfully. */
    private List<Document> fulfilments;
}
