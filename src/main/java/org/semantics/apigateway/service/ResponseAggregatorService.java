package org.semantics.apigateway.service;

import lombok.Getter;
import org.semantics.apigateway.api.GettyTransformer;
import org.semantics.apigateway.config.DatabaseConfig;
import org.semantics.apigateway.model.BackendType;
import org.semantics.apigateway.model.responses.AggregatedResourceBody;
import org.semantics.apigateway.model.responses.ApiResponse;
import org.semantics.apigateway.model.responses.TransformedApiResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Getter
public class ResponseAggregatorService {

    private static final Logger logger = LoggerFactory.getLogger(ResponseAggregatorService.class);
    private final Class<? extends AggregatedResourceBody> clazz;

    public ResponseAggregatorService(Class<? extends AggregatedResourceBody> clazz) {
        this.clazz = clazz;
    }

    public TransformedApiResponse transformResponse(ApiResponse response, DatabaseConfig config, String endpoint, boolean paginate, Map<RequestParameter, String> originalQueryParameters) {
        TransformedApiResponse newResponse = new TransformedApiResponse();
        newResponse.setOriginalResponse(response);

        if (response == null) {
            logger.error("Response is null");
            return newResponse;
        }

        if(config.getResponseMapping(endpoint) == null) {
            logger.error("Response mapping is not found for endpoint: {} for {}", endpoint, config.getName());
            return newResponse;
        }

        String nestedJsonKey = getNestedJsonKey(config, endpoint);
        Object nestedData = extractNestedData(response, nestedJsonKey);
        String paginationKey = config.getResponseMapping(endpoint).getPage();
        String totalCount = config.getResponseMapping(endpoint).getTotalCount();

        if(getData(response.getResponseBody(), paginationKey, originalQueryParameters).isPresent()) {
          try {
            newResponse.setPage((int)Double.parseDouble(getData(response.getResponseBody(), paginationKey, originalQueryParameters).get()));
          } catch (NumberFormatException e) {
          }
          try {
            newResponse.setTotalCollections((long)Double.parseDouble(getData(response.getResponseBody(), totalCount, originalQueryParameters).orElse("0")));
          } catch (NumberFormatException e) {
          }
          newResponse.setPaginate(true);
        }

        if (nestedData == null) {
            logger.error("Expected List or Map for nested JSON key: {}, but found null", nestedJsonKey);
            return newResponse;
        }

        List<AggregatedResourceBody> result = transformData(nestedData, config, endpoint, originalQueryParameters);
        newResponse.setCollection(result);

        logger.info("Transformed response: {} from  {}", result.size(), config.getName());
        return newResponse;
    }

    // Extract nested data from response body based on the key
    private Object extractNestedData(ApiResponse response, String nestedJsonKey) {
        Map<String, Object> responseBody = response.getResponseBody();

        if (nestedJsonKey != null && !nestedJsonKey.isEmpty()) {
            return responseBody.getOrDefault(nestedJsonKey, new ArrayList<>());
        }
        return responseBody;
    }

    // Transform nested data into a list of AggregatedResourceBody
    public List<AggregatedResourceBody> transformData(Object nestedData, DatabaseConfig config, String endpoint, Map<RequestParameter, String> originalQueryParameters) {
        List<AggregatedResourceBody> result = new ArrayList<>();
        if (nestedData instanceof List && !((List) nestedData).isEmpty()) {
            processList((List<?>) nestedData, result, config, endpoint, originalQueryParameters);
        } else if (nestedData instanceof Map && !((Map) nestedData).isEmpty()) {
            Object docs = extractDocsFromMap((Map<?, ?>) nestedData, config, endpoint);
            if(docs != null){
                processDocs(docs, result, config, endpoint, originalQueryParameters);
            }
        }

        return result;
    }

    // Extract docs key from a Map based on configuration
    private Object extractDocsFromMap(Map<?, ?> nestedData, DatabaseConfig config, String endpoint) {
        String docsKey = getDocsKey(config, endpoint);
        return (docsKey != null && !docsKey.isEmpty()) ? nestedData.get(docsKey) : nestedData;
    }

    // Process the documents whether they are a List or single item
    private void processDocs(Object docs, List<AggregatedResourceBody> result, DatabaseConfig config, String endpoint, Map<RequestParameter, String> originalQueryParameters) {
        if (docs instanceof List) {
            processList((List<?>) docs, result, config, endpoint, originalQueryParameters);
        } else if (docs instanceof Map) {
            Map<?, ?> docsMap = (Map<?, ?>) docs;
            if(docsMap.containsKey("collection") && docsMap.size() == 1){
                processList((List<?>) docsMap.get("collection"), result, config, endpoint, originalQueryParameters);
            } else {
                addNewItem(docs, result, config, endpoint, originalQueryParameters);
            }
        } else {
            logger.error("Unexpected document type: {}. Expected List or Map.", docs.getClass().getSimpleName());
        }
    }

    private void addNewItem(Object docs, List<AggregatedResourceBody> result, DatabaseConfig config, String endpoint, Map<RequestParameter, String> originalQueryParameters) {
        AggregatedResourceBody newItem = processItem((Map<String, Object>) docs, config, endpoint, originalQueryParameters);
        if (newItem != null) {
            result.add(newItem);
        }
    }

    // Process list of items and add valid processed items to the result list
    private void processList(List<?> dataList, List<AggregatedResourceBody> result, DatabaseConfig config, String endpoint, Map<RequestParameter, String> originalQueryParameters) {
        for (Object item : dataList) {
            if (item instanceof Map) {
                addNewItem(item, result, config, endpoint, originalQueryParameters);
            } else {
                logger.warn("Skipping non-Map item: {}", item);
            }
        }
    }

    // Process individual map items into AggregatedResourceBody
    private AggregatedResourceBody processItem(Map<String, Object> item, DatabaseConfig config, String endpoint, Map<RequestParameter, String> originalQueryParameters) {
        try {
            if (BackendType.getty.toString().equals(config.getDatabase())) {
                item = new GettyTransformer().transformItem(item);
            }
            return AggregatedResourceBody.fromMap(item, config, endpoint, originalQueryParameters, getClazz().getDeclaredConstructor().newInstance());
        } catch (Exception e) {
            e.printStackTrace();
            logger.error("Error processing item: {}", e.getMessage(), e);
            return null;
        }
    }

    // Helper to get the nested JSON key from config
    private String getNestedJsonKey(DatabaseConfig config, String endpoint) {
        return config.getResponseMapping(endpoint).getNestedJson();
    }

    // Helper to get the documents key from config
    private String getDocsKey(DatabaseConfig config, String endpoint) {
        return config.getResponseMapping(endpoint).getKey();
    }

    private Optional<String> getData(Map<String, Object> responseBody, String key, Map<RequestParameter, String> originalQueryParameters) {
        Optional<String> result = Optional.empty();
        Object value = MappingTransformer.itemValueGetter(responseBody, key,  originalQueryParameters);
        if (value != null) {
            result = Optional.of(value.toString());
        }
        return result;
    }
}
