package com.edifika.communication.shared.infrastructure.clients;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Map;

@Component
public class ResidentialClient {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UserUnit(Long idUserUnit, Long idUnit, Long idBuilding, Integer unitNumber, Long idUser, String status, String relationType) {}

    private final RestClient client;

    public ResidentialClient(@Value("${services.residential.url:http://localhost:8082}") String url) {
        this.client = RestClient.builder().baseUrl(url).build();
    }

    private static String auth() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes s
                ? s.getRequest().getHeader(HttpHeaders.AUTHORIZATION) : null;
    }

    public List<UserUnit> myUnits() {
        return client.get().uri("/api/v1/residential/my-units").header(HttpHeaders.AUTHORIZATION, auth())
                .retrieve().body(new ParameterizedTypeReference<List<UserUnit>>() {});
    }

    public List<UserUnit> residentsByBuilding(Long buildingId) {
        return client.get().uri("/api/v1/residential/buildings/" + buildingId + "/residents").header(HttpHeaders.AUTHORIZATION, auth())
                .retrieve().body(new ParameterizedTypeReference<List<UserUnit>>() {});
    }

    /** Edificios visibles para el usuario (el administrador: solo los suyos). */
    public java.util.Set<Long> myBuildingIds() {
        var list = client.get().uri("/api/v1/residential/buildings").header(HttpHeaders.AUTHORIZATION, auth())
                .retrieve().body(new org.springframework.core.ParameterizedTypeReference<java.util.List<java.util.Map<String, Object>>>() {});
        return list == null ? java.util.Set.of() : list.stream().map(b -> ((Number) b.get("idBuilding")).longValue())
                .collect(java.util.stream.Collectors.toSet());
    }
}
