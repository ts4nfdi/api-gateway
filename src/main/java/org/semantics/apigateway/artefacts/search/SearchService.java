package org.semantics.apigateway.artefacts.search;

import org.apache.lucene.queryparser.classic.ParseException;
import org.semantics.apigateway.collections.CollectionService;
import org.semantics.apigateway.collections.models.TerminologyCollection;
import org.semantics.apigateway.model.CommonRequestParams;
import org.semantics.apigateway.model.RDFResource;
import org.semantics.apigateway.model.TargetDbSchema;
import org.semantics.apigateway.model.responses.AggregatedApiResponse;
import org.semantics.apigateway.model.user.User;
import org.semantics.apigateway.service.*;
import org.semantics.apigateway.service.configuration.ConfigurationLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;


@Service
public class SearchService extends AbstractEndpointService {


    private final SearchLocalIndexerService localIndexer;

    private static final Logger logger = LoggerFactory.getLogger(SearchService.class);
    private final CollectionService collectionService;

    public SearchService(ConfigurationLoader configurationLoader, SearchLocalIndexerService localIndexer, CacheManager cacheManager, JsonLdTransform jsonLdTransform, ResponseTransformerService responseTransformerService, CollectionService collectionService) {
        super(configurationLoader, cacheManager, jsonLdTransform, responseTransformerService, collectionService, RDFResource.class);
        this.localIndexer = localIndexer;
        this.collectionService = collectionService;
    }

    public AggregatedApiResponse performSearch(String query, String database, String targetDbSchema, String collectionId, boolean showResponseConfiguration, Long timeoutMillis) {
        TargetDbSchema targetDbSchemaEnum = targetDbSchema == null ? null : TargetDbSchema.valueOf(targetDbSchema);
        CommonRequestParams commonRequestParams = new CommonRequestParams();
        commonRequestParams.setDatabase(database);
        commonRequestParams.setTargetDbSchema(targetDbSchemaEnum);
        commonRequestParams.setCollectionId(collectionId);
        commonRequestParams.setShowResponseConfiguration(showResponseConfiguration);
        commonRequestParams.setTimeout(timeoutMillis);
        return  performSearch(query, commonRequestParams, null, null);
    }
    
    public AggregatedApiResponse performSearch(
            String query,
            CommonRequestParams params,
            User currentUser,
            ApiAccessor accessor) {
        return performSearch(query, params, currentUser, accessor, null);
    }

    public AggregatedApiResponse performSearch(
            String query,
            CommonRequestParams params,
            User currentUser,
            ApiAccessor accessor,
            String ontology) {
        String endpoint = "search";
        String database = params.getDatabase();
        TargetDbSchema targetDbSchema = params.getTargetDbSchema();
        TerminologyCollection collection = collectionService.getCurrentUserCollection(params.getCollectionId(), currentUser);
        accessor = initAccessor(database, endpoint, accessor, params.getTimeout());
        accessor = applyCollection(accessor, collection, endpoint);
        
        HashMap<RequestParameter, String> requestParameters = new HashMap<>(Map.of(RequestParameter.query, query));
        
        List<String> ontologies = ontology == null ? List.of() : Arrays.stream(ontology.split(","))
                .map(String::trim)
                .filter(id -> !id.isEmpty())
                .toList();
        // Collections already set backend filters. Only forward simple IDs as raw query parameters.
        if (collection == null && !ontologies.isEmpty() && ontologies.stream().allMatch(id -> id.matches("[a-zA-Z0-9._-]+"))) {
            requestParameters.put(RequestParameter.artefact, String.join(",", ontologies));
        }

        try {
            return accessor.get(requestParameters)
                    .thenApply(data -> this.transformApiResponses(data, endpoint, requestParameters))
                    .thenApply(transformedData -> flattenResponseList(transformedData, params, collection))
                    .thenApply(data -> filterOutByCollection(collection, data))
                    .thenApply(data -> filterByOntology(data, ontologies))
                    .thenApply(data -> reIndexResults(query, data))
                    .thenApply(x -> transformJsonLd(x, params))
                    .thenApply(data -> transformForTargetDbSchema(data, targetDbSchema, endpoint))
                    .get();
        } catch (Exception e) {
            logger.error(e.getMessage(), e);
            return null;
        }
    }
    
    // Some backends cannot filter by ontology. Check normalized results before the top-100 cutoff.
    private static AggregatedApiResponse filterByOntology(AggregatedApiResponse data, List<String> ontologies) {
        if (!ontologies.isEmpty()) {
            data.setCollection(data.getCollection().stream()
                    .filter(item -> item.get("ontology") instanceof String id
                            && ontologies.stream().anyMatch(id::equalsIgnoreCase))
                    .toList());
        }
        return data;
    }

    public AggregatedApiResponse suggestConcepts(
            String artifactId,
            String query,
            int offset,
            int size,
            CommonRequestParams params) {
        return suggestConcepts(artifactId, query, offset, size, params, null, null);
    }
    
    public AggregatedApiResponse suggestConcepts(
            String artifactId,
            String query,
            int offset,
            int size,
            CommonRequestParams params,
            User currentUser,
            ApiAccessor accessor) {
        String endpoint = "suggest";
        String database = params.getDatabase();
        TargetDbSchema targetDbSchema = params.getTargetDbSchema();
        TerminologyCollection collection = collectionService.getCurrentUserCollection(params.getCollectionId(), currentUser);
        accessor = initAccessor(database, endpoint, accessor, params.getTimeout());
        accessor = applyCollection(accessor, collection, endpoint);
        
        // TODO add ontology parameter as soon as https://github.com/ts4nfdi/api-gateway/issues/123 has been resolved.
        
        Map<RequestParameter, String> requestParameters = new HashMap<>(Map.of(
                RequestParameter.artefact, artifactId,
                RequestParameter.query, query,
                RequestParameter.size, "" + size,
                RequestParameter.offset, "" + offset
        ));
        
        try {
            return accessor.get(requestParameters)
                    .thenApply(data -> this.transformApiResponses(data, endpoint, requestParameters))
                    .thenApply(transformedData -> flattenResponseList(transformedData, params, collection))
                    .thenApply(data -> filterOutByCollection(collection, data))
                    .thenApply(data -> reIndexResults(query, data))
                    .thenApply(x -> transformJsonLd(x, params))
                    .thenApply(data -> transformForTargetDbSchema(data, targetDbSchema, endpoint))
                    .get();
        } catch (Exception e) {
            logger.error(e.getMessage(), e);
            return null;
        }
    }
    
    private AggregatedApiResponse reIndexResults(String query, AggregatedApiResponse data) {
        List<Map<String, Object>> collection = data.getCollection();
        try {
            collection = this.localIndexer.reIndexResults(query.replace("*", ""), collection, logger);
        } catch (IOException | ParseException e) {
            throw new RuntimeException("Error during re-indexing results", e);
        }
        data.setCollection(collection);
        return data;
    }

}
