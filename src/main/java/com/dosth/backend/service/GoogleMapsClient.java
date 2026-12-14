package com.dosth.backend.service;

import com.dosth.backend.config.GoogleMapsProperties;
import com.dosth.backend.dto.MapsDtos.*;
import com.fasterxml.jackson.databind.*;
import java.net.*;
import java.net.http.HttpTimeoutException;
import java.math.BigDecimal;
import java.util.*;
import javax.net.ssl.SSLException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import static com.dosth.backend.service.MapsProviderException.Reason.*;
import static com.dosth.backend.service.GoogleMapsQuotaService.Api.*;

@Service
public class GoogleMapsClient {
    private final GoogleMapsProperties properties;private final RestClient http;
    private final ObjectMapper json;private final GoogleMapsQuotaService quotas;
    public GoogleMapsClient(GoogleMapsProperties properties,@Qualifier("googleMapsRestClient") RestClient http,ObjectMapper json,GoogleMapsQuotaService quotas){
        this.properties=properties;this.http=http;this.json=json;this.quotas=quotas;
    }
    public Predictions autocomplete(long user,String input){
        text(input,3,200);
        var root=request(PLACES_NEW,user,HttpMethod.POST,URI.create("https://places.googleapis.com/v1/places:autocomplete"),
            "suggestions.placePrediction.placeId,suggestions.placePrediction.text.text",Map.of("input",input));
        var items=array(root,"suggestions");var results=new ArrayList<Prediction>();
        for(var item:items){var p=item.path("placePrediction");if(!p.isObject())throw malformed();results.add(new Prediction(required(p,"placeId",256),required(p.path("text"),"text",2000)));}
        return new Predictions("GOOGLE",List.copyOf(results),results.isEmpty()?"EMPTY_RESULT":"OK");
    }
    public Place place(long user,String id){
        placeId(id);
        var root=request(PLACES_NEW,user,HttpMethod.GET,URI.create("https://places.googleapis.com/v1/places/"+id),
            "id,formattedAddress,location,attributions",null);
        return parsePlace(root,"id");
    }
    public Places geocode(long user,String address){
        text(address,3,500);
        var uri=UriComponentsBuilder.fromUriString("https://geocode.googleapis.com/v4/geocode/address").pathSegment(address).build().encode().toUri();
        return geocodes(request(GEOCODING_V4,user,HttpMethod.GET,uri,"results.placeId,results.formattedAddress,results.location",null));
    }
    public Places reverse(long user,Coordinates point){
        coordinates(point);
        var uri=UriComponentsBuilder.fromUriString("https://geocode.googleapis.com/v4/geocode/location")
            .queryParam("location.latitude",point.latitude()).queryParam("location.longitude",point.longitude()).build().encode().toUri();
        return geocodes(request(GEOCODING_V4,user,HttpMethod.GET,uri,"results.placeId,results.formattedAddress,results.location",null));
    }
    public RoadRoute route(long user,Coordinates origin,Coordinates destination){
        coordinates(origin);coordinates(destination);
        var root=request(COMPUTE_ROUTES,user,HttpMethod.POST,URI.create("https://routes.googleapis.com/directions/v2:computeRoutes"),
            "routes.distanceMeters,routes.duration,routes.polyline.encodedPolyline",
            Map.of("origin",Map.of("location",Map.of("latLng",origin)),"destination",Map.of("location",Map.of("latLng",destination)),"travelMode","DRIVE","computeAlternativeRoutes",false));
        var routes=array(root,"routes");if(routes.isEmpty())throw new MapsProviderException(EMPTY_RESULT);
        var r=routes.get(0);double distance=number(r,"distanceMeters");
        String duration=required(r,"duration",40);if(!duration.matches("[0-9]+(?:\\.[0-9]{1,9})?s"))throw malformed();
        double seconds=new BigDecimal(duration.substring(0,duration.length()-1)).doubleValue();if(!Double.isFinite(seconds))throw malformed();
        return new RoadRoute(distance,seconds,required(r.path("polyline"),"encodedPolyline",16384));
    }
    private Places geocodes(JsonNode root){
        var items=array(root,"results");var places=new ArrayList<Place>();for(var item:items)places.add(parsePlace(item,"placeId"));
        return new Places("GOOGLE",List.copyOf(places),places.size()>1,places.isEmpty()?"EMPTY_RESULT":"OK");
    }
    private Place parsePlace(JsonNode value,String idField){
        String id=required(value,idField,256);if(!id.matches("[A-Za-z0-9_-]{1,256}"))throw malformed();
        var location=value.path("location");if(!location.isObject())throw malformed();
        double lat=signedNumber(location,"latitude"),lng=signedNumber(location,"longitude");
        if(lat < -90||lat>90||lng < -180||lng>180)throw malformed();
        var attribution=new ArrayList<Attribution>();
        if(value.has("attributions"))for(var item:array(value,"attributions"))attribution.add(new Attribution(required(item,"provider",1000),required(item,"providerUri",2000)));
        return new Place(id,required(value,"formattedAddress",2000),new Coordinates(lat,lng),List.copyOf(attribution));
    }
    private JsonNode request(GoogleMapsQuotaService.Api api,long user,HttpMethod method,URI uri,String fields,Object body){
        if(!properties.enabled())throw new MapsProviderException(FEATURE_DISABLED);
        if(properties.apiKey().isBlank())throw new MapsProviderException(MISSING_CREDENTIAL);
        if(properties.apiKey().length()>256||properties.apiKey().chars().anyMatch(c->c<=32||c>=127))throw new MapsProviderException(INVALID_CREDENTIAL);
        quotas.acquire(api,user);
        try{
            var spec=http.method(method).uri(uri).header("X-Goog-Api-Key",properties.apiKey()).header("X-Goog-FieldMask",fields).contentType(MediaType.APPLICATION_JSON);
            if(body!=null)spec.body(body);
            return spec.exchange((request,response)->{
                int status=response.getStatusCode().value();
                if(status==400||status==401||status==403){
                    byte[] error=response.getBody().readNBytes(65537);
                    if(error.length<=65536){
                        try{
                            var details=json.readTree(error).path("error").path("details");
                            if(details.isArray())for(var detail:details)if("API_KEY_INVALID".equals(detail.path("reason").asText()))throw new MapsProviderException(INVALID_CREDENTIAL);
                        }catch(com.fasterxml.jackson.core.JsonProcessingException|NullPointerException ignored){/* Status mapping remains authoritative for unstructured errors. */}
                    }
                }
                if(status==401)throw new MapsProviderException(HTTP_401);
                if(status==403)throw new MapsProviderException(HTTP_403);
                if(status==429)throw new MapsProviderException(HTTP_429);
                if(status>=500)throw new MapsProviderException(HTTP_5XX);
                if(status<200||status>=300)throw new MapsProviderException(status==400?UNSUPPORTED_OPERATION:PROVIDER_UNAVAILABLE);
                byte[] bytes=response.getBody().readNBytes(65537);if(bytes.length>65536)throw malformed();
                if(new String(bytes,java.nio.charset.StandardCharsets.UTF_8).contains(properties.apiKey()))throw malformed();
                var root=json.readTree(bytes);if(root==null||!root.isObject()||root.has("error"))throw malformed();
                var pending=new ArrayDeque<JsonNode>();pending.add(root);
                while(!pending.isEmpty()){
                    var value=pending.removeFirst();
                    if(value.isTextual()&&value.textValue().contains(properties.apiKey()))throw malformed();
                    if(value.isContainerNode())value.forEach(pending::addLast);
                }
                return root;
            });
        }catch(MapsProviderException e){throw e;}
        catch(Exception error){
            for(Throwable cause=error;cause!=null;cause=cause.getCause()){
                if(cause instanceof SSLException)throw new MapsProviderException(TLS_FAILURE);
                if(cause instanceof UnknownHostException)throw new MapsProviderException(DNS_FAILURE);
                if(cause instanceof java.net.SocketTimeoutException||cause instanceof HttpTimeoutException)throw new MapsProviderException(NETWORK_TIMEOUT);
                if(cause instanceof com.fasterxml.jackson.core.JsonProcessingException)throw malformed();
            }
            throw new MapsProviderException(PROVIDER_UNAVAILABLE);
        }
    }
    public static void text(String value,int min,int max){if(value==null||value.isBlank()||value.length()<min||value.length()>max||value.chars().anyMatch(Character::isISOControl))throw new com.dosth.backend.common.exception.ApiException(HttpStatus.BAD_REQUEST,"MAPS_INVALID_INPUT","Invalid Maps input");}
    public static void placeId(String id){if(id==null||!id.matches("[A-Za-z0-9_-]{1,256}"))throw new com.dosth.backend.common.exception.ApiException(HttpStatus.BAD_REQUEST,"MAPS_INVALID_PLACE_ID","Invalid place identifier");}
    public static void coordinates(Coordinates point){if(point==null||point.latitude()==null||point.longitude()==null||!Double.isFinite(point.latitude())||!Double.isFinite(point.longitude())||Math.abs(point.latitude())>90||Math.abs(point.longitude())>180)throw new com.dosth.backend.common.exception.ApiException(HttpStatus.BAD_REQUEST,"MAPS_INVALID_COORDINATES","Invalid coordinates");}
    private static JsonNode array(JsonNode root,String field){var value=root.path(field);if(value.isMissingNode())return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode();if(!value.isArray()||value.size()>100)throw malformed();return value;}
    private static String required(JsonNode root,String field,int max){var value=root.path(field);if(!value.isTextual()||value.asText().isBlank()||value.asText().length()>max)throw malformed();return value.asText();}
    private static double signedNumber(JsonNode root,String field){var value=root.path(field);if(!value.isNumber()||!Double.isFinite(value.doubleValue()))throw malformed();return value.doubleValue();}
    private static double number(JsonNode root,String field){double value=signedNumber(root,field);if(value<0)throw malformed();return value;}
    private static MapsProviderException malformed(){return new MapsProviderException(MALFORMED_RESPONSE);}
}
