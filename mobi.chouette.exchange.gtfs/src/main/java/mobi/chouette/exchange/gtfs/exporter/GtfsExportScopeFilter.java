package mobi.chouette.exchange.gtfs.exporter;

import mobi.chouette.common.Context;
import mobi.chouette.exchange.exporter.AbstractExporterCommand;
import mobi.chouette.model.*;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Écarte des fichiers GTFS annexes, chargés pour tout le référentiel, ce qui pointe vers des lignes hors du périmètre
 * d'un export global. Sans périmètre dans le contexte, tout est conservé.
 */
class GtfsExportScopeFilter {

    private final Set<Long> lineIds;

    @SuppressWarnings("unchecked")
    GtfsExportScopeFilter(Context context) {
        lineIds = (Set<Long>) context.get(AbstractExporterCommand.EXPORT_SCOPE_LINE_IDS);
    }

    List<FareRule> fareRules(List<FareRule> rules) {
        if (lineIds == null) {
            return rules;
        }
        // Une règle est écrite une fois par ligne : on en écrit une copie limitée aux lignes du périmètre, sans toucher à l'entité
        return rules.stream().map(this::restrict).filter(rule -> !rule.getLines().isEmpty()).collect(Collectors.toList());
    }

    List<Attribution> attributions(List<Attribution> attributions) {
        return filter(attributions, a -> inScope(a.getLine(), a.getVehicleJourney()));
    }

    List<TripExtension> tripExtensions(List<TripExtension> tripExtensions) {
        return filter(tripExtensions, t -> inScope(t.getLine(), t.getVehicleJourney()));
    }

    List<Transfers> transfers(List<Transfers> transfers, ExportableData collection) {
        if (lineIds == null) {
            return transfers;
        }
        Set<Long> stopIds = collection == null ? Set.of() : Stream.concat(collection.getPhysicalStops().stream(), collection.getCommercialStops().stream())
                .map(StopArea::getId)
                .collect(Collectors.toSet());
        return filter(transfers, t -> inScope(t.getFromLine()) && inScope(t.getToLine())
                && isExported(t.getFromStop(), stopIds) && isExported(t.getToStop(), stopIds));
    }

    private <T> List<T> filter(List<T> elements, Predicate<T> predicate) {
        return lineIds == null ? elements : elements.stream().filter(predicate).collect(Collectors.toList());
    }

    private FareRule restrict(FareRule rule) {
        FareRule restricted = new FareRule();
        restricted.setObjectId(rule.getObjectId());
        restricted.setOriginId(rule.getOriginId());
        restricted.setDestinationId(rule.getDestinationId());
        restricted.setContainsId(rule.getContainsId());
        restricted.setLines(rule.getLines().stream().filter(this::inScope).collect(Collectors.toList()));
        return restricted;
    }

    private boolean inScope(Line line) {
        return line == null || lineIds.contains(line.getId());
    }

    // La ligne suffit quand elle est connue : évite de charger la course et son itinéraire un par un
    private boolean inScope(Line line, VehicleJourney vehicleJourney) {
        if (line != null || vehicleJourney == null || vehicleJourney.getRoute() == null) {
            return inScope(line);
        }
        return inScope(vehicleJourney.getRoute().getLine());
    }

    private static boolean isExported(StopArea stop, Set<Long> stopIds) {
        return stop == null || stopIds.contains(stop.getId());
    }
}
