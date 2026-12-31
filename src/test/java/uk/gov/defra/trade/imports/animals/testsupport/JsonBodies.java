package uk.gov.defra.trade.imports.animals.testsupport;

import org.skyscreamer.jsonassert.Customization;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.skyscreamer.jsonassert.RegularExpressionValueMatcher;
import org.skyscreamer.jsonassert.comparator.CustomComparator;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonComparator;

public final class JsonBodies {

    private JsonBodies() {}

    public static JsonComparator strictExceptFieldMatching(String field, String pattern) {
        return JsonAssert.comparator(new CustomComparator(
            JSONCompareMode.STRICT,
            new Customization(field, new RegularExpressionValueMatcher<>(pattern))));
    }
}
