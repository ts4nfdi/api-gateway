package org.semantics.apigateway.service;

import org.semantics.apigateway.collections.CollectionService;
import org.semantics.apigateway.collections.models.CollectionResource;
import org.semantics.apigateway.collections.models.TerminologyCollection;
import org.semantics.apigateway.config.DatabaseConfig;
import org.semantics.apigateway.model.CommonRequestParams;
import org.semantics.apigateway.model.TargetDbSchema;
import org.semantics.apigateway.model.responses.*;
import org.semantics.apigateway.model.user.User;
import org.semantics.apigateway.service.configuration.ConfigurationLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;
import java.util.stream.Stream;


@Service
public abstract class AbstractEndpointService {
    
    @Value("${application.timeout_ms.maxvalue}")
    private Long providerMaxTimeoutMillis;

    protected final ConfigurationLoader configurationLoader;
    private final ResponseTransformerService responseTransformerService;
    private final CacheManager cacheManager;
    private final JsonLdTransform jsonLdTransform;
    protected final ResponseAggregatorService aggregatorTransformer;
    protected final CollectionService collectionService;
    private final List<DatabaseConfig> ontologyConfigs;

    protected static final Logger logger = LoggerFactory.getLogger(AbstractEndpointService.class);

    public AbstractEndpointService(ConfigurationLoader configurationLoader, CacheManager cacheManager, JsonLdTransform jsonLdTransform, ResponseTransformerService responseTransformerService, CollectionService collectionService, Class<? extends AggregatedResourceBody> clazz) {
        this.configurationLoader = configurationLoader;
        this.ontologyConfigs = configurationLoader.getDatabaseConfigs();
        this.jsonLdTransform = jsonLdTransform;
        this.responseTransformerService = responseTransformerService;
        this.cacheManager = cacheManager;
        this.aggregatorTransformer = new ResponseAggregatorService(clazz);
        this.collectionService = collectionService;
    }

    public ApiAccessor getAccessor(Long timeoutMillis) {
        long actualTimeoutMillis;
        if (timeoutMillis == null || timeoutMillis < 0 || timeoutMillis > providerMaxTimeoutMillis) {
            actualTimeoutMillis = providerMaxTimeoutMillis;
        } else {
            actualTimeoutMillis = timeoutMillis;
        }
        
        return new ApiAccessor(this.cacheManager,  actualTimeoutMillis);
    }

    protected AggregatedApiResponse transformForTargetDbSchema(AggregatedApiResponse data, TargetDbSchema targetDbSchemaEnum, String endpoint) {
        return transformForTargetDbSchema(data, targetDbSchemaEnum, endpoint, true);
    }

    protected AggregatedApiResponse transformForTargetDbSchema(AggregatedApiResponse data, TargetDbSchema targetDbSchemaEnum, String endpoint, Boolean isList) {
        String targetDbSchema = targetDbSchemaEnum == null ? "" : targetDbSchemaEnum.toString();

        if (targetDbSchema != null && !targetDbSchema.isEmpty()) {
            try {
                Map<String, Object> transformedResults = responseTransformerService.transformAndStructureResults(data.getCollection(), targetDbSchema, endpoint, isList, data.isPaginate(), data.getPage(), data.getTotalCount(), getStructuredUnsupportedParameters(data));
                logger.debug("Transformed results for database schema: {}", transformedResults);
                AggregatedApiResponse transformedResponse = new AggregatedApiResponse();
                transformedResponse.setCollection(Collections.singletonList(transformedResults));
                transformedResponse.setList(false);
                transformedResponse.setOriginalResponses(data.getOriginalResponses());
                return transformedResponse;
            } catch (Exception e) {
                throw new RuntimeException("Error transforming results for target database schema", e);
            }
        } else {
            for(Map<String, Object> resultElement : data.getCollection()) {
                var unsupportedParameters = getStructuredUnsupportedParameters(data);
                if (!unsupportedParameters.isEmpty()) {
                    resultElement.put("unsupportedSources", unsupportedParameters);
                }
            }
            return data;
        }
    }

    protected Map<String, SortedSet<String>> getStructuredUnsupportedParameters(AggregatedApiResponse data) {
        HashMap<String, SortedSet<String>> unsupportedParams = new HashMap<>();
        for (ApiResponse originalResponse : data.getOriginalResponses()) {
            var unsupportedParamsForResponse = originalResponse.getUnsupportedParams();
            if (!CollectionUtils.isEmpty(unsupportedParamsForResponse)) {
                for (RequestParameter param : unsupportedParamsForResponse) {
                    SortedSet<String> backendsForParam = unsupportedParams.get(param.name());
                    if (backendsForParam == null) {
                        backendsForParam = new TreeSet<>();
                        unsupportedParams.put(param.name(), backendsForParam);
                    }
                    DatabaseConfig dbConfig = configurationLoader.findBestMatchingConfig(originalResponse.getUrl());
                    if (dbConfig != null) {
                        backendsForParam.add(dbConfig.getType());
                    } else {
                        logger.error("Unable to find configuration for url {}", originalResponse.getUrl());
                    }
                }
            }
        }
        return unsupportedParams;
    }

    protected Map<String, UrlConfig> buildUrls(String database, String endpoint) {
        String[] databases = (database == null || database.isEmpty()) ? new String[0] : database.split(",");
        Stream<DatabaseConfig> configStream;

        if (databases.length == 0) {
            configStream = ontologyConfigs.stream();
        } else {
            configStream = ontologyConfigs.stream()
                    .filter(config -> Arrays.stream(databases)
                            .map(String::toLowerCase)
                            .anyMatch(f -> f.equals(config.getName()) || f.equals(config.getType())));
        }

        Map<String, UrlConfig> apiUrls = configStream.collect(
                Collectors.toMap(
                        config -> config.getUrl(endpoint),
                        config -> config.getUrlConfig(endpoint)
                )
        );

        if (apiUrls.isEmpty()) {
            String possible = ontologyConfigs.stream()
                    .map(DatabaseConfig::getName)
                    .collect(Collectors.joining(", "));
            throw new IllegalArgumentException("Database not found: " + database + ". Possible values: " + possible);
        }

        return apiUrls;
    }

    protected AggregatedApiResponse filterPropertiesToDisplay(AggregatedApiResponse
                                                                      transformedResponse, CommonRequestParams commonRequestParams) {
        List<String> displayFields = commonRequestParams.getDisplay();
        if (displayFields == null || displayFields.isEmpty()) {
            return transformedResponse;
        }

        List<Map<String, Object>> collection = transformedResponse.getCollection();
        collection = collection.stream()
                .map(item -> {
                    Map<String, Object> newItem = new HashMap<>();
                    displayFields.forEach(field -> {
                        if (item.containsKey(field)) {
                            newItem.put(field, item.get(field));
                        }
                    });
                    return newItem;
                })
                .collect(Collectors.toList());

        transformedResponse.setCollection(collection);
        return transformedResponse;
    }

    protected AggregatedApiResponse transformJsonLd(AggregatedApiResponse transformedResponse, CommonRequestParams
            commonRequestParams) {
        String type = "";
        Map<String, String> context = new HashMap<>();
        try {
            Class<? extends AggregatedResourceBody> clazz = this.aggregatorTransformer.getClazz();
            type = jsonLdTransform.getTypeURI(clazz);
            context = jsonLdTransform.generateContext(clazz, commonRequestParams.getDisplay());
        } catch (Exception e) {
            logger.error("Error transforming json Ld", e);
        }
        transformedResponse = filterPropertiesToDisplay(transformedResponse, commonRequestParams);
        transformedResponse.setCollection(jsonLdTransform.convertToJsonLd(transformedResponse.getCollection(), type, context));
        return transformedResponse;
    }

    protected List<TransformedApiResponse> transformApiResponses(Map<String, ApiResponse> apiData, String
            endpoint, Map<RequestParameter, String> originalQueryParameters) {
        return transformApiResponses(apiData, endpoint, false, originalQueryParameters);
    }

    protected List<TransformedApiResponse> transformApiResponses(Map<String, ApiResponse> apiData, String
            endpoint, boolean paginate, Map<RequestParameter, String> originalQueryParameters) {
        return apiData.entrySet().stream()
                .map(x -> this.transformSingleApiResponse(x, endpoint, paginate, originalQueryParameters))
                .collect(Collectors.toList());
    }

    protected TransformedApiResponse transformSingleApiResponse(Map.Entry<String, ApiResponse> entry, String
            endpoint, boolean paginate, Map<RequestParameter, String> originalQueryParameters) {
        String url = entry.getKey();
        ApiResponse results = entry.getValue();
        DatabaseConfig config = null;
        try {
            config = this.configurationLoader.findBestMatchingConfig(url);
        } catch (Exception e) {
            logger.error("Error getting config for URL: {}", url, e);
        }

        return aggregatorTransformer.transformResponse(results, config, endpoint, paginate, originalQueryParameters);
    }

    protected AggregatedApiResponse singleResponse(TransformedApiResponse transformedResponse, CommonRequestParams
            commonRequestParams) {
        if (transformedResponse == null) {
            AggregatedApiResponse emptyResponse = new AggregatedApiResponse();
            emptyResponse.setList(false);
            emptyResponse.setOriginalResponses(Collections.singletonList(transformedResponse.getOriginalResponse()));
            return emptyResponse;
        }

        AggregatedApiResponse aggregatedApiResponse = flattenResponseList(transformedResponse, commonRequestParams);
        aggregatedApiResponse.setList(false);
        aggregatedApiResponse.setOriginalResponses(Collections.singletonList(transformedResponse.getOriginalResponse()));

        return aggregatedApiResponse;
    }

    protected AggregatedApiResponse flattenResponseList(TransformedApiResponse data, CommonRequestParams
            commonRequestParams) {
        return flattenResponseList(List.of(data), commonRequestParams, null);
    }


    protected AggregatedApiResponse flattenResponseList(List<TransformedApiResponse> data,
                                                        CommonRequestParams commonRequestParams,
                                                        TerminologyCollection terminologyCollection) {
        AggregatedApiResponse aggregatedApiResponse = new AggregatedApiResponse();
        boolean showResponseConfiguration = commonRequestParams.isShowResponseConfiguration();
        boolean displayEmptyValues = commonRequestParams.isDisplayEmptyValues();
        aggregatedApiResponse.setShowConfig(showResponseConfiguration);
        aggregatedApiResponse.setTerminologyCollection(terminologyCollection);

        List<Map<String, Object>> aggregatedCollections = data.stream()
                .map(x -> x.getCollection(showResponseConfiguration, displayEmptyValues))
                .flatMap(List::stream)
                .sorted((m1, m2) -> {
                    String label1 = (String) m1.getOrDefault("label", "");
                    String label2 = (String) m2.getOrDefault("label", "");
                    if (label1 == null) {
                        label1 = "";
                    }

                    if (label2 == null) {
                        label2 = "";
                    }

                    return label1.compareTo(label2);
                })
                .toList();

        aggregatedApiResponse.setCollection(aggregatedCollections);

        aggregatedApiResponse.setOriginalResponses(
                data.stream().map(TransformedApiResponse::getOriginalResponse)
                        .toList()
        );

        return aggregatedApiResponse;
    }

    protected AggregatedApiResponse filterOutByTerminologies
            (List<CollectionResource> terminologies, AggregatedApiResponse data) {
        if (terminologies == null || terminologies.isEmpty() || data == null || data.getCollection() == null) {
            return data;
        }

        List<Map<String, Object>> collection = data.getCollection();
        collection = collection.stream()
                .filter(map -> terminologies.stream().anyMatch(terminology ->
                        matchesTerminology(map, terminology)))
                .toList();
        data.setCollection(collection);

        return data;
    }

    private boolean matchesTerminology(Map<String, Object> map, CollectionResource terminology) {
        String sourceBaseUrl = (String) map.get("source_name");
        if (!terminology.getSource().equals(sourceBaseUrl)) {
            return false;
        }

        String ontologyIri = (String) map.get("ontology_iri");
        String iri = (String) map.get("iri");
        String ontology = (String) map.get("ontology");
        String shortForm = (String) map.get("short_form");


        String terminologyUri = terminology.getUri();
        if (terminologyUri != null && terminologyUri.equals(ontologyIri)) {
            return true;
        }

        if (terminologyUri != null && terminologyUri.equals(iri)) {
            return true;
        }

        String terminologyLabel = terminology.getLabel();
        if (terminologyLabel != null && terminologyLabel.equalsIgnoreCase(ontology)) {
            return true;
        }

        return shortForm != null && shortForm.equalsIgnoreCase(terminology.getLabel());
    }

    protected AggregatedApiResponse filterOutByCollection(TerminologyCollection
                                                                  terminologiesCollection, AggregatedApiResponse data) {
        if (terminologiesCollection == null) {
            return data;
        }

        return filterOutByTerminologies(terminologiesCollection.getTerminologies(), data);
    }

    protected AggregatedApiResponse paginate(TransformedApiResponse response, CommonRequestParams
            commonRequestParams, int page) {
        AggregatedApiResponse aggregatedApiResponse = new AggregatedApiResponse();
        aggregatedApiResponse.setPaginate(true);

        if (response == null) {
            return aggregatedApiResponse;
        }

        if (response.getPage() == 0) {
            enforcePagination(response, page);
        }

        boolean showResponseConfiguration = commonRequestParams.isShowResponseConfiguration();
        boolean displayEmpty = commonRequestParams.isDisplayEmptyValues();

        aggregatedApiResponse.setTotalCount(response.getTotalCollections());
        aggregatedApiResponse.setPage(response.getPage());
        aggregatedApiResponse.setCollection(response.getCollection(showResponseConfiguration, displayEmpty));
        aggregatedApiResponse.setShowConfig(showResponseConfiguration);
        aggregatedApiResponse.setOriginalResponses(List.of(response.getOriginalResponse()));

        return aggregatedApiResponse;
    }

    protected AggregatedApiResponse listResponse(TransformedApiResponse response, CommonRequestParams
            commonRequestParams) {
        AggregatedApiResponse aggregatedApiResponse = new AggregatedApiResponse();
        aggregatedApiResponse.setPaginate(false);

        if (response == null) {
            return aggregatedApiResponse;
        }

        boolean showResponseConfiguration = commonRequestParams.isShowResponseConfiguration();
        boolean displayEmpty = commonRequestParams.isDisplayEmptyValues();

        aggregatedApiResponse.setCollection(response.getCollection(showResponseConfiguration, displayEmpty));
        aggregatedApiResponse.setShowConfig(showResponseConfiguration);
        aggregatedApiResponse.setOriginalResponses(List.of(response.getOriginalResponse()));

        return aggregatedApiResponse;
    }

    private void enforcePagination(TransformedApiResponse response, int page) {
        int pageSize = PaginatedResponse.PAGE_SIZE;
        int start = (page - 1) * pageSize;
        int end = Math.min(start + pageSize, response.getCollection().size());
        List<AggregatedResourceBody> collection = response.getCollection().subList(start, end);

        response.setPage(page);
        response.setTotalCollections(response.getCollection().size());
        response.setCollection(collection);
    }

    protected ApiAccessor initAccessor(String database, String endpoint, ApiAccessor accessor, Long timeoutMillis) {
        Map<String, UrlConfig> apiUrls = buildUrls(database, endpoint);


        if (accessor == null) {
            accessor = getAccessor(timeoutMillis);
        }

        accessor.setUrls(apiUrls);
        accessor.setLogger(logger);
        return accessor;
    }

    protected ApiAccessor applyCollection(ApiAccessor accessor, TerminologyCollection collection, String endpoint) {
        if (collection == null) {
            return accessor;
        }
        Map<String, UrlConfig> urls = new HashMap<>();
        Map<String, List<CollectionResource>> sources = collection.getTerminologies().
                stream().collect(Collectors.groupingBy(CollectionResource::getSource));

        sources.forEach((source, resources) -> {
            DatabaseConfig config = this.configurationLoader.getConfigByName(source);
            String collectionKey = config.getResponseMapping(endpoint).getCollectionFilter();
            String url = config.getUrl(endpoint);
            String terminologies = resources.stream()
                    .map(CollectionResource::getLabel)
                    .collect(Collectors.joining(","));

            if (url.contains("?") && collectionKey != null) {
                url = url + "&" + collectionKey + "=" + terminologies;
            } else if (collectionKey != null) {
                url = url + "?" + collectionKey + "=" + terminologies;
            }

            urls.put(url, config.getUrlConfig(endpoint));
        });
        accessor.setUrls(urls);
        return accessor;
    }


    public TransformedApiResponse selectResultsByDatabase(List<TransformedApiResponse> apiResponse, String
            database) {
        TransformedApiResponse a = null;
        // TODO: update this to merge the results instead of returning only one the first one

        if (database != null) {
            a = apiResponse.stream()
                    .filter(x -> !x.getCollection().isEmpty() && x.getCollection().get(0).getBackendType().equals(database))
                    .findFirst()
                    .orElse(null);
        }


        if (a == null) {
            a = apiResponse.stream().filter(x -> !x.getCollection().isEmpty())
                    .findFirst().orElse(emptyResponse(apiResponse.get(0).getOriginalResponse()));
        }

        return a;
    }
    
    private TransformedApiResponse emptyResponse(ApiResponse original) {
        TransformedApiResponse emptyResponse = new TransformedApiResponse();
        emptyResponse.setOriginalResponse(original);
        return emptyResponse;
    }

    protected CompletableFuture<AggregatedApiResponse> paginatedListBase(String artefactId, String resourceUri, String endpoint, Map<RequestParameter, String> apiParameters, CommonRequestParams params,
                                   Integer page, ApiAccessor accessor, User currentUser) {

        String database = params.getDatabase();
        accessor = initAccessor(database, endpoint, accessor, params.getTimeout());
        accessor = applyCollection(accessor, collectionService.getCurrentUserCollection(params.getCollectionId(), currentUser), endpoint);
        
        apiParameters.putAll(getRequestIds(accessor, artefactId, resourceUri));
        apiParameters.put(RequestParameter.page, "" + page);

        return accessor.get(apiParameters)
                .thenApply(data -> this.transformApiResponses(data, endpoint, true, apiParameters))
                .thenApply(data -> selectResultsByDatabase(data, database))
                .thenApply(x -> paginate(x, params, page))
                .thenApply(x -> transformJsonLd(x, params));
    }

    protected Object paginatedList(String acronym, String uri, String endpoint, Map<RequestParameter, String> apiParameters, CommonRequestParams params,
                                   Integer page, ApiAccessor accessor, User currentUser) {

        TargetDbSchema targetDbSchema = params.getTargetDbSchema();

        return paginatedListBase(acronym, uri, endpoint, apiParameters, params, page, accessor, currentUser)
                .thenApply(data -> transformForTargetDbSchema(data, targetDbSchema, endpoint, true));
    }

    protected Object paginatedList(String id, String endpoint, Map<RequestParameter, String> apiParameters, CommonRequestParams params, Integer
            page, ApiAccessor accessor,  User currentUser) {
        return paginatedList(id, null, endpoint, apiParameters, params, page, accessor, currentUser);
    }

    protected CompletableFuture<AggregatedApiResponse> paginatedListRaw(String acronym, String uri, String endpoint,
                                                                        Map<RequestParameter, String> apiParameters, CommonRequestParams params, Integer page, ApiAccessor accessor, User currentUser) {

        return paginatedListBase(acronym, uri, endpoint, apiParameters, params, page, accessor, currentUser);
    }

    protected CompletableFuture<AggregatedApiResponse> findAll(String artefactId, String resourceUri, String endpoint, CommonRequestParams params, ApiAccessor accessor, User currentUser) {
        String database = params.getDatabase();
        accessor = initAccessor(database, endpoint, accessor, params.getTimeout());
        accessor = applyCollection(accessor, collectionService.getCurrentUserCollection(params.getCollectionId(), currentUser), endpoint);
        Map<RequestParameter, String> apiParameters = getRequestIds(accessor, artefactId, resourceUri);

        return accessor.get(apiParameters)
                .thenApply(data -> this.transformApiResponses(data, endpoint, apiParameters))
                .thenApply(data -> selectResultsByDatabase(data, database))
                .thenApply(data -> listResponse(data, params))
                .thenApply(x -> transformJsonLd(x, params));
    }

    protected CompletableFuture<AggregatedApiResponse> findAll(String id, String endpoint, CommonRequestParams params, ApiAccessor
            accessor,  User currentUser) {
        return findAll(id, null, endpoint, params, accessor,  currentUser);
    }

    private Map<RequestParameter, String> getRequestIds(ApiAccessor accessor, String artefactId, String resourceUri) {
        HashMap<RequestParameter, String> result = new HashMap<>();
        result.put(RequestParameter.artefact, artefactId);
        
        if (resourceUri != null && !resourceUri.isEmpty()) {
            resourceUri = URLDecoder.decode(resourceUri, StandardCharsets.UTF_8);
            String encodedUrl = URLEncoder.encode(resourceUri, StandardCharsets.UTF_8);
            result.put(RequestParameter.resourceUri, encodedUrl);
            accessor.setUnDecodeUrl(true);
        }
        
        return result;
    }

    protected CompletableFuture<AggregatedApiResponse> findUriBase(String id, String resourceUri, String endpoint, Map<RequestParameter, String> apiParameters, CommonRequestParams params, ApiAccessor
            accessor,  User currentUser) {
        String database = params.getDatabase();
        accessor = initAccessor(database, endpoint, accessor,  params.getTimeout());
        accessor = applyCollection(accessor, collectionService.getCurrentUserCollection(params.getCollectionId(), currentUser), endpoint);
        apiParameters.putAll(getRequestIds(accessor, id, resourceUri));

        return accessor.get(apiParameters)
                .thenApply(data -> this.transformApiResponses(data, endpoint, apiParameters))
                .thenApply(x -> filterById(x, apiParameters))
                .thenApply(data -> selectResultsByDatabase(data, database))
                .thenApply(x -> singleResponse(x, params))
                .thenApply(x -> transformJsonLd(x, params));
    }

    protected AggregatedApiResponse findUri(String id, String resourceUri, String endpoint, Map<RequestParameter, String> apiParameters, CommonRequestParams params, ApiAccessor
            accessor,  User currentUser) {
        TargetDbSchema targetDbSchema = params.getTargetDbSchema();
        try {
            return findUriBase(id, resourceUri, endpoint, apiParameters, params, accessor, currentUser)
                    .thenApply(data -> transformForTargetDbSchema(data, targetDbSchema, endpoint, false))
                    .get();
        } catch (InterruptedException | ExecutionException e) {
            logger.error(e.getMessage(), e);
            return null;
        }
    }

    protected CompletableFuture<AggregatedApiResponse> findUriRaw(String id, String uri, String endpoint,
                                                                  Map<RequestParameter, String> apiParameters, CommonRequestParams params, ApiAccessor accessor, User currentUser) {

        return findUriBase(id, uri, endpoint, apiParameters, params, accessor, currentUser);
    }

    private List<TransformedApiResponse> filterById
            (List<TransformedApiResponse> apiResponses, Map<RequestParameter, String> ids) {

        String resourceUri = ids.get(RequestParameter.resourceUri);
        String artefactId = ids.get(RequestParameter.artefact);
        
        if (artefactId == null && resourceUri == null
        || artefactId != null && resourceUri != null) {
            return apiResponses;
        }
        
        String id = artefactId == null ? resourceUri : artefactId;
        
        return apiResponses.stream().peek(x -> {
                    List<AggregatedResourceBody> filtered = x.getCollection().stream().filter(y -> y.getShortForm().equalsIgnoreCase(id) || y.getIri().equals(id)).toList();
                    x.setCollection(filtered);
                })
                .filter(x -> !x.getCollection().isEmpty())
                .toList();
    }

    protected AggregatedApiResponse emptyOnError(String endpoint, Throwable ex) {
        logger.warn("Failed to fetch '{}' while building combined entities response", endpoint, ex);
        AggregatedApiResponse empty = new AggregatedApiResponse();
        empty.setOriginalResponses(new ArrayList<>());
        empty.setCollection(new ArrayList<>());
        return empty;
    }

    protected AggregatedApiResponse mergeAggregatedResponses(AggregatedApiResponse... responses) {
        AggregatedApiResponse merged = new AggregatedApiResponse();
        List<Map<String, Object>> collection = new ArrayList<>();
        List<ApiResponse> originalResponses = new ArrayList<>();
        long totalCount = 0;
        boolean paginate = false;
        int page = 0;

        for (AggregatedApiResponse r : responses) {
            if (r == null) continue;
            if (r.getCollection() != null) collection.addAll(r.getCollection());
            if (r.getOriginalResponses() != null) originalResponses.addAll(r.getOriginalResponses());
            totalCount += r.getTotalCount();
            paginate = r.isPaginate();
            page = r.getPage();
        }

        merged.setCollection(collection);
        merged.setOriginalResponses(originalResponses);
        merged.setTotalCount(totalCount);
        merged.setPaginate(paginate);
        merged.setPage(page);
        merged.setEndpoint("entities");
        merged.setList(true);
        return merged;
    }

}