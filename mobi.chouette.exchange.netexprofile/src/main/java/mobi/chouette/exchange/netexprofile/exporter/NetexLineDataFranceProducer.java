package mobi.chouette.exchange.netexprofile.exporter;

import lombok.extern.slf4j.Slf4j;
import mobi.chouette.common.Context;
import mobi.chouette.common.FileUtil;
import mobi.chouette.common.JobData;
import mobi.chouette.exchange.metadata.Metadata;
import mobi.chouette.exchange.metadata.NeptuneObjectPresenter;
import mobi.chouette.exchange.netexprofile.Constant;
import mobi.chouette.exchange.netexprofile.ConversionUtil;
import mobi.chouette.exchange.netexprofile.exporter.producer.*;
import mobi.chouette.exchange.report.ActionReporter;
import mobi.chouette.exchange.report.IO_TYPE;
import mobi.chouette.model.*;
import mobi.chouette.model.JourneyPattern;
import mobi.chouette.model.Line;
import mobi.chouette.model.Network;
import mobi.chouette.model.Route;
import mobi.chouette.model.VehicleJourney;
import org.apache.commons.lang3.StringUtils;
import org.rutebanken.netex.model.*;
import org.rutebanken.netex.model.DestinationDisplay;
import org.rutebanken.netex.model.ScheduledStopPoint;

import javax.xml.bind.Marshaller;
import java.io.File;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.stream.Collectors;

import static mobi.chouette.exchange.netexprofile.exporter.producer.NetexProducerUtils.isSet;
import static mobi.chouette.exchange.netexprofile.exporter.producer.NetexProducerUtils.netexId;
import static mobi.chouette.exchange.netexprofile.util.NetexObjectIdTypes.PASSENGER_STOP_ASSIGNMENT;

@Slf4j
public class NetexLineDataFranceProducer extends NetexProducer implements Constant {

    protected static final String ID_STRUCTURE_REGEXP_SPECIAL_CHARACTER = "([^0-9A-Za-z-_:])";
    private static final ObjectFactory netexObjectFactory = new ObjectFactory();
    private static final OrganisationFranceProducer organisationFranceProducer = new OrganisationFranceProducer();
    private static final NetworkFranceProducer networkFranceProducer = new NetworkFranceProducer();
    private static final LineFranceProducer lineFranceProducer = new LineFranceProducer();
    private static final RouteFranceProducer routeFranceProducer = new RouteFranceProducer();
    private static final RouteLinkProducer routeLinkProducer = new RouteLinkProducer();
    private static final CalendarFranceProducer calendarFranceProducer = new CalendarFranceProducer();
    private static final ServiceJourneyFranceProducer serviceJourneyFranceProducer = new ServiceJourneyFranceProducer();
    private static final DirectionProducer directionProducer = new DirectionProducer();
    private static final ServiceJourneyPatternFranceProducer serviceJourneyPatternFranceProducer = new ServiceJourneyPatternFranceProducer();
    private final List<String> alreadyProcessedRouteSections = new ArrayList<>();

    public void produce(Context context) throws Exception {

        NetexprofileExportParameters parameters = (NetexprofileExportParameters) context.get(Constant.CONFIGURATION);
        alreadyProcessedRouteSections.clear();

        ActionReporter reporter = ActionReporter.Factory.getInstance();
        JobData jobData = (JobData) context.get(JOB_DATA);
        Path outputPath = Paths.get(jobData.getPathName(), OUTPUT);
        ExportableData exportableData = (ExportableData) context.get(EXPORTABLE_DATA);
        ExportableNetexData exportableNetexData = (ExportableNetexData) context.get(EXPORTABLE_NETEX_DATA);
        mobi.chouette.model.Line neptuneLine = exportableData.getLine();

        deleteSpacesInIdsAndChangeSpecialCharacters(exportableData, parameters.getDefaultCodespacePrefix());

        // Pour info il n'y a pas de produceAndCollectCommonData car les notices utilisés pour créer ce fichier sont récupérés dans les deux méthodes ci dessous
        produceAndCollectLineData(context, exportableData, exportableNetexData);
        produceAndCollectCalendarData(context, exportableData, exportableNetexData);
        processAlternateIdentifiers(context, exportableNetexData);

        String fileName = ExportedFilenamer.createNetexFranceLineFilename(context, neptuneLine);
        reporter.addFileReport(context, fileName, IO_TYPE.OUTPUT);
        Path filePath = new File(outputPath.toFile(), fileName).toPath();

        Marshaller marshaller = (Marshaller) context.get(MARSHALLER);
        NetexFileWriter writer = new NetexFileWriter();


        Path tmpPath = FileUtil.getTmpPath(filePath);

        writer.writeXmlFile(context, tmpPath, exportableData, exportableNetexData, NetexFragmentMode.LINE, marshaller);

        Files.copy(tmpPath, filePath, StandardCopyOption.REPLACE_EXISTING);

        if (parameters.isAddMetadata()) {
            Metadata metadata = (Metadata) context.get(METADATA);
            if (metadata != null) {
                metadata.getResources().add(
                        metadata.new Resource(fileName, NeptuneObjectPresenter.getName(neptuneLine.getNetwork()), NeptuneObjectPresenter.getName(neptuneLine)));
            }
        }
    }

    private void processAlternateIdentifiers(Context context, ExportableNetexData exportableNetexData) {
        NetexprofileExportParameters parameters = (NetexprofileExportParameters) context.get(Constant.CONFIGURATION);
        if (StringUtils.isEmpty(parameters.getReferentialName())) {
            return;
        }

        processAlternateIdentifier(exportableNetexData.getSharedDayTypes().values(), parameters);
        processAlternateIdentifier(exportableNetexData.getSharedOperatingPeriods().values(), parameters);
        processAlternateIdentifier(exportableNetexData.getSharedUicOperatingPeriods().values(), parameters);
        processAlternateIdentifier(exportableNetexData.getSharedDayTypeAssignments(), parameters);
        processAlternateIdentifier(exportableNetexData.getSharedNetworks().values(), parameters);
        processAlternateIdentifier(exportableNetexData.getSharedLines().values(), parameters);
        processAlternateIdentifier(exportableNetexData.getSharedOrganisations().values(), parameters);
        processAlternateIdentifier(exportableNetexData.getRouteLinks(), parameters);
        processAlternateIdentifier(exportableNetexData.getRoutes(), parameters);
        processAlternateIdentifier(exportableNetexData.getDirections(), parameters);
        processAlternateIdentifier(exportableNetexData.getServiceJourneys(), parameters);
        processAlternateIdentifier(exportableNetexData.getJourneyPatterns(), parameters);
        processAlternateIdentifier(exportableNetexData.getStopAssignments().values(), parameters);
        processAlternateIdentifier(exportableNetexData.getSharedDestinationDisplays().values(), parameters);
        processAlternateIdentifier(exportableNetexData.getServiceJourneyPatterns(), parameters);

    }

    private void processAlternateIdentifier(Collection<? extends DataManagedObjectStructure> objectsToModify, NetexprofileExportParameters parameters) {

        String customPrefix = parameters.getDefaultCodespacePrefix();
        String originalPrefix = parameters.getReferentialName().replace("mobiiti_", "").toUpperCase();


        for (DataManagedObjectStructure dataManagedObjectStructure : objectsToModify) {
            if (customPrefix.equals(originalPrefix)) {
                NetexProducerUtils.removeAlternateIdentifier(dataManagedObjectStructure);
            } else {
                NetexProducerUtils.revertPrefixInAlternateIdentifier(dataManagedObjectStructure, originalPrefix, customPrefix);
            }
        }

    }

    private void produceAndCollectCalendarData(Context context, ExportableData exportableData, ExportableNetexData exportableNetexData) {
        calendarFranceProducer.produce(context, exportableData, exportableNetexData);
    }

    /**
     * On remplace dans les object_id les espaces par rien, les caractères spéciaux par un _
     * On remplace le nom de l'espace de données qui constitue la première partie de l'object id par le defaultCodespacePrefix si il est différent (defaultCodespacePrefix vient du nameNetexOffre dans Okina/Baba)
     *
     * @param exportableData
     * @param defaultCodespacePrefix
     */
    private void deleteSpacesInIdsAndChangeSpecialCharacters(ExportableData exportableData, String defaultCodespacePrefix) {
        for (Network network : exportableData.getNetworks()) {
            network.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(network.getObjectId(), defaultCodespacePrefix));
            for (Line line : network.getLines()) {
                line.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(line.getObjectId(), defaultCodespacePrefix));
                if (line.getAccessibilityAssessment() != null) {
                    line.getAccessibilityAssessment().setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(line.getAccessibilityAssessment().getObjectId(), defaultCodespacePrefix));
                    if (line.getAccessibilityAssessment().getAccessibilityLimitation() != null) {
                        line.getAccessibilityAssessment().getAccessibilityLimitation().setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(line.getAccessibilityAssessment().getAccessibilityLimitation().getObjectId(), defaultCodespacePrefix));
                    }
                }
            }
        }
        for (Route route : exportableData.getRoutes()) {
            route.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(route.getObjectId(), defaultCodespacePrefix));
            route.getLine().setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(route.getLine().getObjectId(), defaultCodespacePrefix));
            for (mobi.chouette.model.RoutePoint routePoint : route.getRoutePoints()) {
                routePoint.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(routePoint.getObjectId(), defaultCodespacePrefix));
                if (routePoint.getScheduledStopPoint() != null) {
                    routePoint.getScheduledStopPoint().setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(routePoint.getScheduledStopPoint().getObjectId(), defaultCodespacePrefix));
                }
            }
        }
        for (JourneyPattern journeyPattern : exportableData.getJourneyPatterns()) {
            journeyPattern.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(journeyPattern.getObjectId(), defaultCodespacePrefix));
            for (StopPoint stopPoint : journeyPattern.getStopPoints()) {
                stopPoint.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(stopPoint.getObjectId(), defaultCodespacePrefix));
                stopPoint.getScheduledStopPoint().setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(stopPoint.getScheduledStopPoint().getObjectId(), defaultCodespacePrefix));
                if (stopPoint.getDestinationDisplay() != null) {
                    stopPoint.getDestinationDisplay().setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(stopPoint.getDestinationDisplay().getObjectId(), defaultCodespacePrefix));
                }
            }

            for (RouteSection routeSection : journeyPattern.getRouteSections()) {
                routeSection.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(routeSection.getObjectId(), defaultCodespacePrefix));
            }
        }
        for (Timetable timetable : exportableData.getTimetables()) {
            timetable.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(timetable.getObjectId(), defaultCodespacePrefix));
        }
        for (VehicleJourney vehicleJourney : exportableData.getVehicleJourneys()) {
            vehicleJourney.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(vehicleJourney.getObjectId(), defaultCodespacePrefix));
            if (vehicleJourney.getAccessibilityAssessment() != null) {
                vehicleJourney.getAccessibilityAssessment().setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(vehicleJourney.getAccessibilityAssessment().getObjectId(), defaultCodespacePrefix));
                if (vehicleJourney.getAccessibilityAssessment().getAccessibilityLimitation() != null) {
                    vehicleJourney.getAccessibilityAssessment().getAccessibilityLimitation().setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(vehicleJourney.getAccessibilityAssessment().getAccessibilityLimitation().getObjectId(), defaultCodespacePrefix));
                }
            }
        }
        for (Company company : exportableData.getCompanies()) {
            company.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(company.getObjectId(), defaultCodespacePrefix));
        }
        for (ConnectionLink connectionLink : exportableData.getConnectionLinks()) {
            connectionLink.setObjectId(replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(connectionLink.getObjectId(), defaultCodespacePrefix));
        }

        exportableData.getLine().setObjectId(exportableData.getLine().getObjectId().replace(SANITIZED_REPLACEMENT_CODE, "-"));
    }

    private String replaceAllSpacesAndSpecialCharacterAndReplaceNameDataSpace(String objectId, String defaultCodespacePrefix) {
        objectId = objectId.replaceAll("\\s+", "");
        objectId = objectId.replaceAll(ID_STRUCTURE_REGEXP_SPECIAL_CHARACTER, "_");

        String[] nameDataSpace = objectId.split(":");
        if (!nameDataSpace[0].equals(defaultCodespacePrefix)) {
            objectId = objectId.replace(nameDataSpace[0], defaultCodespacePrefix);
        }

        if (objectId.endsWith(SANITIZED_REPLACEMENT_CODE)) {
            objectId = objectId.replaceFirst(SANITIZED_REPLACEMENT_CODE + "$", ":");
        }

        objectId = objectId.replace(SANITIZED_REPLACEMENT_CODE, "-");
        return objectId;
    }

    private void produceAndCollectLineData(Context context, ExportableData exportableData, ExportableNetexData exportableNetexData) {
        NetexprofileExportParameters configuration = (NetexprofileExportParameters) context.get(CONFIGURATION);

        mobi.chouette.model.Network neptuneNetwork = exportableData.getLine().getNetwork();
        org.rutebanken.netex.model.Network netexNetwork = exportableNetexData.getSharedNetworks().get(neptuneNetwork.getObjectId());

        if (netexNetwork == null) {
            netexNetwork = networkFranceProducer.produce(context, neptuneNetwork);
            exportableNetexData.getSharedNetworks().put(neptuneNetwork.getObjectId(), netexNetwork);
        }

        mobi.chouette.model.Line line = exportableData.getLine();

        org.rutebanken.netex.model.Line_VersionStructure netexLine = lineFranceProducer.produce(context, line);
        exportableNetexData.setLine(netexLine);
        exportableNetexData.getSharedLines().put(line.getObjectId(), netexLine);

        for (Company company : exportableData.getCompanies()) {
            if (!exportableNetexData.getSharedOrganisations().containsKey(company.getObjectId())) {
                Organisation_VersionStructure organisation = organisationFranceProducer.produce(context, company);
                exportableNetexData.getSharedOrganisations().put(company.getObjectId(), organisation);
            }
        }

        for (mobi.chouette.model.Route neptuneRoute : exportableData.getRoutes()) {
            exportableNetexData.getRoutes().add(routeFranceProducer.produce(context, neptuneRoute));
        }

        producerAndCollectDirection(exportableData.getRoutes(), exportableNetexData);

        for (JourneyPattern neptuneJourneyPattern : exportableData.getJourneyPatterns()) {
            exportableNetexData.getServiceJourneyPatterns().add(serviceJourneyPatternFranceProducer.produce(neptuneJourneyPattern, context));

            for (RouteSection routeSection : neptuneJourneyPattern.getRouteSections()) {

                if (!alreadyProcessedRouteSections.contains(routeSection.getObjectId())) {
                    org.rutebanken.netex.model.RouteLink routeLink = routeLinkProducer.produce(context, routeSection);
                    exportableNetexData.getRouteLinks().add(routeLink);
                    alreadyProcessedRouteSections.add(routeSection.getObjectId());
                }

            }
        }

        produceAndCollectScheduledStopPoints(exportableData.getRoutes(), exportableNetexData);

        produceAndCollectPassengerStopAssignments(exportableData.getRoutes(), exportableNetexData, configuration);

        List<Route> activeRoutes = exportableData.getVehicleJourneys().stream().map(VehicleJourney::getRoute).distinct().collect(Collectors.toList());
        produceAndCollectDestinationDisplays(context, activeRoutes, exportableNetexData);

        for (mobi.chouette.model.VehicleJourney vehicleJourney : exportableData.getVehicleJourneys()) {
            exportableNetexData.getServiceJourneys().add(serviceJourneyFranceProducer.produce(context, vehicleJourney, configuration.isExportExternalIds()));
        }

    }

    private void producerAndCollectDirection(List<Route> routes, ExportableNetexData exportableNetexData) {
        for (Route route : routes) {
            route.getStopPoints().stream()
                    .filter(Objects::nonNull)
                    .max(Comparator.comparing(StopPoint::getPosition))
                    .ifPresent(lastStopPoint ->
                            exportableNetexData.getDirections().add(directionProducer.produce(lastStopPoint))
                    );
        }
    }

    private void produceAndCollectScheduledStopPoints(List<mobi.chouette.model.Route> routes, ExportableNetexData exportableNetexData) {
        for (mobi.chouette.model.Route route : routes) {
            for (JourneyPattern journeyPattern : route.getJourneyPatterns()) {
                for (StopPoint stopPoint : journeyPattern.getStopPoints()) {
                    if (stopPoint != null) {
                        collectScheduledStopPoint(stopPoint.getScheduledStopPoint(), exportableNetexData);
                    }
                }
                for (RouteSection routeSection : journeyPattern.getRouteSections()) {
                    collectPotentiallMissingScheduledStopPoint(routeSection.getFromScheduledStopPoint(), exportableNetexData);
                    collectPotentiallMissingScheduledStopPoint(routeSection.getToScheduledStopPoint(), exportableNetexData);
                }
            }
            for (mobi.chouette.model.RoutePoint routePoint : route.getRoutePoints()) {
                collectScheduledStopPoint(routePoint.getScheduledStopPoint(), exportableNetexData);
            }
        }
    }

    public void collectScheduledStopPoint(mobi.chouette.model.ScheduledStopPoint chouetteScheduledStopPoint, ExportableNetexData exportableNetexData) {
        if (chouetteScheduledStopPoint != null) {
            if (isSet(chouetteScheduledStopPoint.getContainedInStopAreaRef().getObject())) {
                ScheduledStopPoint scheduledStopPoint = netexFactory.createScheduledStopPoint();
                NetexProducerUtils.populateIdAndVersion(chouetteScheduledStopPoint, scheduledStopPoint);


                LocationStructure locationStructure = new LocationStructure();
                locationStructure.setLatitude(chouetteScheduledStopPoint.getContainedInStopAreaRef().getObject().getLatitude());

                locationStructure.setLongitude(chouetteScheduledStopPoint.getContainedInStopAreaRef().getObject().getLongitude());

                scheduledStopPoint.setLocation(locationStructure);
                exportableNetexData.getScheduledStopPoints().put(scheduledStopPoint.getId(), scheduledStopPoint);
            } else {
                throw new RuntimeException(
                        "ScheduledStopPoint with id : " + chouetteScheduledStopPoint.getObjectId() + " is not contained in a StopArea. Cannot produce ScheduledStopPoint.");
            }
        }
    }

    public void collectPotentiallMissingScheduledStopPoint(mobi.chouette.model.ScheduledStopPoint chouetteScheduledStopPoint, ExportableNetexData exportableNetexData) {
        if (chouetteScheduledStopPoint != null) {
            if (isSet(chouetteScheduledStopPoint.getContainedInStopAreaRef().getObject())) {
                ScheduledStopPoint scheduledStopPoint = netexFactory.createScheduledStopPoint();
                NetexProducerUtils.populateIdAndVersion(chouetteScheduledStopPoint, scheduledStopPoint);
                if (!exportableNetexData.getScheduledStopPoints().containsKey(scheduledStopPoint.getId())) {
                    LocationStructure locationStructure = new LocationStructure();
                    locationStructure.setLatitude(chouetteScheduledStopPoint.getContainedInStopAreaRef().getObject().getLatitude());
                    locationStructure.setLongitude(chouetteScheduledStopPoint.getContainedInStopAreaRef().getObject().getLongitude());
                    scheduledStopPoint.setLocation(locationStructure);
                    exportableNetexData.getScheduledStopPoints().put(scheduledStopPoint.getId(), scheduledStopPoint);
                }
            } else {
                log.warn("ScheduledStopPoint with id : {} is not contained in a StopArea. Cannot produce ScheduledStopPoint.", chouetteScheduledStopPoint.getObjectId());
            }
        }
    }

    private void produceAndCollectDestinationDisplays(Context context, List<mobi.chouette.model.Route> routes, ExportableNetexData exportableNetexData) {
        for (mobi.chouette.model.Route route : routes) {
            for (JourneyPattern journeyPattern : route.getJourneyPatterns()) {
                mobi.chouette.model.DestinationDisplay ddjp = journeyPattern.getDestinationDisplay();
                if (ddjp != null) {
                    addDestinationDisplay(context, ddjp, exportableNetexData);
                }
                for (StopPoint stopPoint : journeyPattern.getStopPoints()) {
                    if (stopPoint != null) {
                        mobi.chouette.model.DestinationDisplay ddsp = stopPoint.getDestinationDisplay();
                        if (ddsp != null) {
                            addDestinationDisplay(context, ddsp, exportableNetexData);
                        }
                    }
                }
            }
        }
    }

    protected void addDestinationDisplay(Context context, mobi.chouette.model.DestinationDisplay dd, ExportableNetexData exportableNetexData) {
        DestinationDisplay netexDestinationDisplay = netexFactory.createDestinationDisplay();
        NetexProducerUtils.populateIdAndVersion(dd, netexDestinationDisplay);
        netexDestinationDisplay.setFrontText(ConversionUtil.getMultiLingualString(dd.getFrontText()));
        exportableNetexData.getDestinationDisplays().put(netexDestinationDisplay.getId(), netexDestinationDisplay);
    }

    private void produceAndCollectPassengerStopAssignments(List<mobi.chouette.model.Route> routes, ExportableNetexData exportableNetexData,
                                                           NetexprofileExportParameters parameters) {
        for (mobi.chouette.model.Route route : routes) {
            for (JourneyPattern journeyPattern : route.getJourneyPatterns()) {
                for (StopPoint stopPoint : journeyPattern.getStopPoints()) {
                    if (stopPoint != null) {
                        collectPassengerStopAssignment(exportableNetexData, parameters, stopPoint.getScheduledStopPoint(), BigInteger.valueOf(stopPoint.getPosition() + 1));
                    }
                }
            }
            for (mobi.chouette.model.RoutePoint routePoint : route.getRoutePoints()) {
                if (routePoint.getScheduledStopPoint() != null) {
                    collectPassengerStopAssignment(exportableNetexData, parameters, routePoint.getScheduledStopPoint(), BigInteger.valueOf(1));
                }
            }
        }
    }

    private void collectPassengerStopAssignment(ExportableNetexData exportableNetexData, NetexprofileExportParameters parameters, mobi.chouette.model.ScheduledStopPoint scheduledStopPoint, BigInteger order) {
        if (isSet(scheduledStopPoint)) {
            String passengerStopAssignmentIdSuffix = scheduledStopPoint.objectIdSuffix();
            String passengerStopAssignmentId = netexId(scheduledStopPoint.objectIdPrefix(), PASSENGER_STOP_ASSIGNMENT, passengerStopAssignmentIdSuffix);
            PassengerStopAssignment stopAssignment = createPassengerStopAssignment(scheduledStopPoint, passengerStopAssignmentId, parameters);
            NetexProducerUtils.addAlternateIdentifier(stopAssignment, passengerStopAssignmentId);
            stopAssignment.setOrder(order);
            exportableNetexData.getStopAssignments().put(stopAssignment.getId(), stopAssignment);
        } else {
            throw new RuntimeException(
                    "ScheduledStopPoint with id : " + scheduledStopPoint.getObjectId() + " is not contained in a StopArea. Cannot produce StopAssignment.");
        }
    }

    private PassengerStopAssignment createPassengerStopAssignment(mobi.chouette.model.ScheduledStopPoint scheduledStopPoint, String stopAssignmentId, NetexprofileExportParameters parameters) {
        PassengerStopAssignment passengerStopAssignment = netexFactory.createPassengerStopAssignment().withVersion(NETEX_DEFAULT_OBJECT_VERSION).withId(stopAssignmentId)
                .withOrder(BigInteger.valueOf(0));

        ScheduledStopPointRefStructure scheduledStopPointRef = netexFactory.createScheduledStopPointRefStructure();
        NetexProducerUtils.populateReferenceIDFM(scheduledStopPoint, scheduledStopPointRef);

        passengerStopAssignment.setScheduledStopPointRef(netexFactory.createScheduledStopPointRef(scheduledStopPointRef));

        if (isSet(scheduledStopPoint.getContainedInStopAreaRef().getObject())) {
            mobi.chouette.model.StopArea containedInStopArea = scheduledStopPoint.getContainedInStopAreaRef().getObject();

            if (parameters.isExportGeneratedMissingQuays() || !containedInStopArea.getQuayAutoGenerated()) {
                QuayRefStructure quayRefStruct = netexFactory.createQuayRefStructure();
                NetexProducerUtils.populateReference(containedInStopArea, quayRefStruct, parameters.isExportStops());
                quayRefStruct.setVersionRef("any");
                passengerStopAssignment.setQuayRef(netexObjectFactory.createQuayRef(quayRefStruct));
            } else if (containedInStopArea.getParent() != null) {
                StopPlaceRefStructure stopPlaceRefStructure = netexFactory.createStopPlaceRefStructure();
                NetexProducerUtils.populateReference(containedInStopArea.getParent(), stopPlaceRefStructure, parameters.isExportStops());
                stopPlaceRefStructure.setVersionRef("any");
                passengerStopAssignment.setStopPlaceRef(netexObjectFactory.createStopPlaceRef(stopPlaceRefStructure));
            }
        }

        passengerStopAssignment.setId(passengerStopAssignment.getId() + ":LOC");
        passengerStopAssignment.setVersion("any");

        return passengerStopAssignment;
    }

}
