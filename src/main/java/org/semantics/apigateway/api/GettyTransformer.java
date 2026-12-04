package org.semantics.apigateway.api;

import java.util.HashMap;
import java.util.Map;

/**
 * Pre-processes raw items of the Getty reconciliation API before the yml mapping is applied:
 * - "aat/300198841" -> id "http://vocab.getty.edu/aat/300198841"
 * - adds "vocabulary" = ID prefix (aat, tgn, ulan), used for ontology in getty.yml
 * - adds "shortId" = local ID (300198841), used for shortForm in getty.yml
 */
public class GettyTransformer {

    private static final String BASE_URI = "http://vocab.getty.edu/";

    public Map<String, Object> transformItem(Map<String, Object> item) {
        if (item == null || !(item.get("id") instanceof String id) || id.startsWith("http")) {
            return item;
        }

        Map<String, Object> transformedItem = new HashMap<>(item);
        transformedItem.put("id", BASE_URI + id);

        int slash = id.indexOf('/');
        if (slash > 0) {
            transformedItem.put("vocabulary", id.substring(0, slash));
        }
        transformedItem.put("shortId", id.substring(slash + 1));
        return transformedItem;
    }
}
