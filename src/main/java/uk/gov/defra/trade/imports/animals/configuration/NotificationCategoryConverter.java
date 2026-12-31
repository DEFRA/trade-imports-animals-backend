package uk.gov.defra.trade.imports.animals.configuration;

import org.springframework.core.convert.converter.Converter;
import org.springframework.stereotype.Component;
import uk.gov.defra.trade.imports.animals.notification.NotificationCategory;

@Component
public class NotificationCategoryConverter implements Converter<String, NotificationCategory> {

    @Override
    public NotificationCategory convert(String setId) {
        return NotificationCategory.fromSetId(setId);
    }
}
