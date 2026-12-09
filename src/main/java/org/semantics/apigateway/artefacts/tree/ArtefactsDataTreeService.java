package org.semantics.apigateway.artefacts.tree;

import org.semantics.apigateway.collections.CollectionService;
import org.semantics.apigateway.config.DatabaseConfig;
import org.semantics.apigateway.model.CommonRequestParams;
import org.semantics.apigateway.model.Endpoints;
import org.semantics.apigateway.model.RDFResource;
import org.semantics.apigateway.model.responses.AggregatedApiResponse;
import org.semantics.apigateway.model.responses.AggregatedResourceBody;
import org.semantics.apigateway.model.user.User;
import org.semantics.apigateway.service.*;
import org.semantics.apigateway.service.configuration.ConfigurationLoader;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;


@Service
public class ArtefactsDataTreeService extends AbstractEndpointService {

    public ArtefactsDataTreeService(ConfigurationLoader configurationLoader, CacheManager cacheManager, JsonLdTransform transform, ResponseTransformerService responseTransformerService, CollectionService collectionService) {
        super(configurationLoader, cacheManager, transform, responseTransformerService, collectionService, RDFResource.class);
    }

    public Object getRoots(String artefactId, CommonRequestParams params, ApiAccessor accessor, User currentUser) {
        if (artefactId == null || artefactId.isEmpty()) {
            return new AggregatedApiResponse();
        }
        String endpoint = Endpoints.concepts_roots.toString();
        accessor = initAccessor(params.getDatabase(), endpoint, accessor, params.getTimeout());
        return findAll(artefactId, endpoint, params, accessor, currentUser).thenApply(x -> {
            x.setCollection(sortChildren(x.getCollection()));
            return x;
        }).thenApply(x -> transformForTargetDbSchema(x, params.getTargetDbSchema(), endpoint, true));
    }

    public Object getChildren(String artefactId, String resourceUri, Map<RequestParameter, String> apiParameters, CommonRequestParams params, Integer page, ApiAccessor accessor,  User currentUser) {
        if (artefactId == null || artefactId.isEmpty() || resourceUri == null || resourceUri.isEmpty()) {
            return Collections.EMPTY_LIST;
        }

        String endpoint = Endpoints.concepts_children.toString();
        DatabaseConfig databaseConfig = configurationLoader.getConfigByName(params.getDatabase());
        accessor = initAccessor(params.getDatabase(), endpoint, accessor, params.getTimeout());
        if (databaseConfig.isOls2()) {
            resourceUri = URLEncoder.encode(URLEncoder.encode(resourceUri, StandardCharsets.UTF_8)); // OLS2 requires URI double encoding
        }
        return paginatedList(artefactId, resourceUri, endpoint, apiParameters, params, page, accessor,  currentUser);
    }

    public Object getTree(String artefactId, String resourceUri, CommonRequestParams params, ApiAccessor accessor, User currentUser) {
        if (artefactId == null || artefactId.isEmpty() || resourceUri == null || resourceUri.isEmpty()) {
            return Collections.EMPTY_LIST;
        }
        String endpoint = Endpoints.concept_tree.toString();
        DatabaseConfig databaseConfig = configurationLoader.getConfigByName(params.getDatabase());
        accessor = initAccessor(params.getDatabase(), endpoint, accessor, params.getTimeout());
        String finalUri = resourceUri;
        if (databaseConfig.isOls2()) {
            finalUri = URLEncoder.encode(URLEncoder.encode(resourceUri, StandardCharsets.UTF_8)); // OLS2 requires URI double encoding
        }

        return findAll(artefactId, finalUri, endpoint, params, accessor, currentUser)
                .thenApply(data -> transformForTargetDbSchema(data, params.getTargetDbSchema(), endpoint))
                // TODO subsume the two below under the one above
                .thenApply(data -> databaseConfig.isOls() ? buildOlsTree(data, artefactId, resourceUri, params, currentUser) : data)
                .thenApply(data -> databaseConfig.isOntoPortal() ? transformAllNestedChildren(data, databaseConfig, endpoint, new HashMap<>()) : data);
    }

    private AggregatedApiResponse buildOlsTree(AggregatedApiResponse data, String artefactId, String resourceUri, CommonRequestParams params, User currentUser) {
        List<Map<String, Object>> pathToRoot = data.getCollection();
        List<Map<String, Object>> cleanedPath = new ArrayList<>();
        Map<String, Object> leafNode = findUri(artefactId, resourceUri, Endpoints.concept_details.toString(), new HashMap<>(), params, null, currentUser).getCollection().get(0);

        for (Map<String, Object> child : pathToRoot) {
            if (child.get("iri").equals("http://www.w3.org/2002/07/owl#Thing")) {
                continue; // Skip the root node (owl:Thing)
            }

            child.put("children", cleanedPath.isEmpty() ? Collections.singletonList(leafNode) : Collections.singletonList(cleanedPath.get(cleanedPath.size() - 1)));
            cleanedPath.add(child);
        }

        data.setCollection(cleanedPath.isEmpty() ? Collections.emptyList() : Collections.singletonList(cleanedPath.get(cleanedPath.size() - 1)));
        return data;
    }

    private AggregatedApiResponse transformAllNestedChildren(AggregatedApiResponse data, DatabaseConfig databaseConfig, String endpoint, Map<RequestParameter, String> originalQueryParameters) {
        List<Map<String, Object>> items = data.getCollection();
        items.forEach(item -> {
            List<Map<String, Object>> transformedChildren = transformNestedChildren((List<Map<String, Object>>) item.get("children"), databaseConfig, endpoint, originalQueryParameters);
            item.put("children", transformedChildren);
        });
        data.setCollection(items);
        return data;
    }

    private List<Map<String, Object>> transformNestedChildren(List<Map<String, Object>> children, DatabaseConfig databaseConfig, String endpoint, Map<RequestParameter, String> originalQueryParameters) {
        if (children == null || children.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> transformedChildren = new ArrayList<>();

        children.forEach(child -> {

            List<AggregatedResourceBody> transformedData = aggregatorTransformer.transformData(child, databaseConfig, endpoint, originalQueryParameters);
            if (transformedData == null || transformedData.isEmpty()) {
                return;
            }

            Map<String, Object> transformedChild = transformedData.get(0).toMap(false, true);
            transformedChild.put("children", transformNestedChildren((List<Map<String, Object>>) transformedChild.get("children"), databaseConfig, endpoint,  originalQueryParameters));
            transformedChildren.add(transformedChild);
        });

        return sortChildren(transformedChildren);
    }

    private List<Map<String, Object>> sortChildren(List<Map<String, Object>> children) {
        if (children == null || children.isEmpty()) {
            return Collections.emptyList();
        }
        children.sort((a, b) -> {
            String labelA = a.get("label") != null ? a.get("label").toString() : a.get("iri").toString();
            String labelB = b.get("label") != null ? b.get("label").toString() : b.get("iri").toString();
            return labelA.compareToIgnoreCase(labelB);
        });
        return children;
    }
}

