package mobi.chouette.exchange.gtfs.importer;

import com.jamonapi.Monitor;
import com.jamonapi.MonitorFactory;
import lombok.extern.log4j.Log4j;
import mobi.chouette.common.Color;
import mobi.chouette.common.Context;
import mobi.chouette.common.chain.Command;
import mobi.chouette.common.chain.CommandFactory;
import mobi.chouette.dao.RouteDAO;
import mobi.chouette.dao.RoutePointDAO;
import mobi.chouette.dao.RouteSectionDAO;
import mobi.chouette.dao.VehicleJourneyAtStopDAO;
import mobi.chouette.dao.VehicleJourneyDAO;
import mobi.chouette.model.*;
import mobi.chouette.model.type.PTDirectionEnum;
import org.apache.commons.collections4.CollectionUtils;

import javax.ejb.EJB;
import javax.ejb.Stateless;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import javax.naming.InitialContext;
import javax.naming.NamingException;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Log4j
@Stateless(name = RouteMergerCommand.COMMAND)
public class RouteMergerCommand implements Command {

    public static final String COMMAND = "RouteMergerCommand";


    @EJB
    private RouteDAO routeDAO;
    @EJB
    private RouteSectionDAO routeSectionDAO;
    @EJB
    private RoutePointDAO routePointDAO;
    @EJB
    private VehicleJourneyDAO vehicleJourneyDAO;
    @EJB
    private VehicleJourneyAtStopDAO vehicleJourneyAtStopDAO;
    private final Map<Long, Set<PTDirectionEnum>> lineDirections = new HashMap<>();

    public static final Comparator<StopPoint> STOP_POINT_POSITION_COMPARATOR = Comparator.comparingInt(StopPoint::getPosition);

    @Override
    @TransactionAttribute(TransactionAttributeType.REQUIRED)
    public boolean execute(Context context) throws Exception {


        LocalDateTime start = LocalDateTime.now();



        Monitor monitor = MonitorFactory.start(COMMAND);
        // bean @Stateless mutualisé : la map ne doit pas conserver les lignes d'un job précédent
        lineDirections.clear();
        buildLineDirectionsMap();

        GtfsImportParameters params = (GtfsImportParameters) context.get(CONFIGURATION);

		for (Map.Entry<Long, Set<PTDirectionEnum>> lineDirectionEntry : lineDirections.entrySet()) {
			for (PTDirectionEnum ptDirectionEnum : lineDirectionEntry.getValue()) {
				launchMergeForLineAndDirection(lineDirectionEntry.getKey(), ptDirectionEnum, params.isRenameRoutesAfterMerge());
				// Ecriture en base puis vidage de la session Hibernate, pour éviter qu'elle grossisse
				// et que chaque auto-flush revérifie toutes les entités déjà chargées
				long flushStart = System.nanoTime();
				routeDAO.flush();
				routeDAO.clear();
				log.info("RouteMerger timing lineId=" + lineDirectionEntry.getKey() + " direction=" + ptDirectionEnum
						+ " : final flush+clear=" + elapsedMs(flushStart) + " ms");

			}

		}
		launchRenameRouteObjectId();

        LocalDateTime end = LocalDateTime.now();
        Duration duration = Duration.between(start, end);
        long hours = duration.toHours();
        long minutes = duration.toMinutes() % 60;
        long seconds = duration.getSeconds() % 60;
        log.info("RouteMergerCommand duration:" + " - " + hours + " hours, " + minutes + " minutes, " + seconds + " seconds");


        log.info(Color.MAGENTA + monitor.stop() + Color.NORMAL);
        return SUCCESS;
    }

	/**
	 * Execute a loop on all routes of a specific line/direction to check and merge route that can be merged
	 * The loop is executed as long as merge happens and stops when no merge could be done.
	 *
	 * @param lineId                 Id of the line on which merges must be done
	 * @param ptDirectionEnum        Direction on which merges must be done
	 * @param renameRoutesAfterMerge Rename routes with all journey pattern departure and arrival stop names (eg: "A / B -> C / D")
	 */
	private void launchMergeForLineAndDirection(Long lineId, PTDirectionEnum ptDirectionEnum, boolean renameRoutesAfterMerge) {
		int nbMerge = 0;
		while (mergeLineAndDirection(lineId, ptDirectionEnum)) {
			nbMerge++;
		}
		if (nbMerge == 0 || !renameRoutesAfterMerge) {
			return;
		}
		List<Route> routes = routeDAO.findByLineIdAndDirection(lineId, ptDirectionEnum);
		if (CollectionUtils.isEmpty(routes)) {
			return;
		}
		for (Route route : routes) {
			// Use sets to remove duplicates
			Set<String> departuresStopNames = route.getJourneyPatterns().stream().map(jp -> jp.getDepartureStopPoint().getScheduledStopPoint().getContainedInStopAreaRef().getObject().getName()).sorted().collect(Collectors.toCollection(LinkedHashSet::new));
			Set<String> arrivalStopNames = route.getJourneyPatterns().stream().map(jp -> jp.getArrivalStopPoint().getScheduledStopPoint().getContainedInStopAreaRef().getObject().getName()).sorted().collect(Collectors.toCollection(LinkedHashSet::new));
			route.setName(String.format("%s -> %s", String.join(" / ", departuresStopNames), String.join(" / ", arrivalStopNames)));
		}
	}

	public void launchRenameRouteObjectId() {
		List<Route> routes = routeDAO.findAll();

		// Map pour stocker temporairement les nouveaux ObjectID et vérifier les doublons
		Map<String, Route> newObjectIdMap = new HashMap<>();
		List<Route> routesToUpdate = new ArrayList<>();
		int iterator = 1;

		for (Route route : routes) {
			String baseObjectId = processRouteObjectId(route);
			String newRouteObjectId = baseObjectId;

			// Vérifier si l'ObjectID de base existe déjà
			if (newObjectIdMap.containsKey(baseObjectId)) {
				// Trouver un ObjectID unique en incrémentant un suffixe
				int suffix = 1;
				while (newObjectIdMap.containsKey(baseObjectId + "_" + suffix)) {
					suffix++;
				}
				newRouteObjectId = baseObjectId + "_" + suffix;
			}

			// Vérifier aussi si le nouvel ObjectID n'existe pas déjà en base
			while (routeDAO.existsByObjectId(newRouteObjectId)) {
				iterator++;
				newRouteObjectId = baseObjectId + "_" + iterator;
			}

			// Mettre à jour l'ObjectID de la route
			route.setObjectId(newRouteObjectId);
			newObjectIdMap.put(newRouteObjectId, route);
			routesToUpdate.add(route);
		}

		// Sauvegarder toutes les routes modifiées en une seule opération
		routesToUpdate.stream().map(route -> routeDAO.update(route));
	}

	public String processRouteObjectId(Route route) {
        // Vérification de base
        if (route == null || route.getObjectId() == null || route.getLine() == null) {
            throw new IllegalArgumentException("Route or its required properties are null");
        }

        String[] routeObjectIdParts = route.getObjectId().split(":");
        if (routeObjectIdParts.length < 3) {
            throw new IllegalArgumentException("Invalid objectId format: " + route.getObjectId());
        }

        // Construction de l'ID de base
        String id = routeObjectIdParts[0];
        String middlePart = routeObjectIdParts[1];

        // Gestion de la partie centrale
        if (!middlePart.contains("Route")) {
            id += ":Route:";
        } else {
            id += ":" + middlePart + ":";
        }

        // Gestion de la dernière partie
        String lastPart = routeObjectIdParts[2];
        String[] lastPartComponents = lastPart.split("_");
        if (lastPartComponents.length == 0) {
            throw new IllegalArgumentException("Invalid last part format in objectId: " + lastPart);
        }

        return id + lastPartComponents[0] + "_" + route.getLine().getId() + "_" + route.getDirection();
    }

    /**
     * Compares each route to other routes with same line/direction and merge them if possible.
     * The function exits after the first merge is done
     *
     * @param lineId          id of the line on which merge must be done
     * @param ptDirectionEnum direction on which merge must be done
     * @return true if any route merged, false otherwise
     */
    private boolean mergeLineAndDirection(Long lineId, PTDirectionEnum ptDirectionEnum) {

        MergeTimings timings = new MergeTimings();
        long start = System.nanoTime();
        List<Route> routes = routeDAO.findByLineIdAndDirection(lineId, ptDirectionEnum);
        timings.findRoutesMs = elapsedMs(start);
        routes = routes.stream().filter(r -> CollectionUtils.isNotEmpty(r.getStopPoints())).collect(Collectors.toList());

        if (CollectionUtils.isEmpty(routes) || routes.size() == 1) {
            return false;
        }

        List<Route> orderedRoutes = sortByNumberOfStops(routes);

        for (Route currentRouteTryingToMerge : orderedRoutes) {


            //collecting all routes different than the current one
            List<Route> otherRoutes = routes.stream()
                    .filter(route -> route != currentRouteTryingToMerge)
                    .collect(Collectors.toList());


            List<Route> orderedOtherRoutes = generateOrderedListBySimilarity(currentRouteTryingToMerge, otherRoutes);

            for (Route otherRoute : orderedOtherRoutes) {
                // looping on each other route and trying to merge the currentRoute with one of any other route

                if (checkAndMergeIfPossible(currentRouteTryingToMerge, otherRoute, timings)) {
                    // a merge has been done for the current line/direction. Exiting the process on this loop.
                    // (to avoid working on old data that have already been merged)
                    timings.totalMs = elapsedMs(start);
                    log.info("RouteMerger timing lineId=" + lineId + " direction=" + ptDirectionEnum + " : " + timings);
                    return true;
                }
            }
        }

        // no merge has been done for this line/direction
        log.info("RouteMerger timing lineId=" + lineId + " direction=" + ptDirectionEnum + " : no merge, total=" + elapsedMs(start)
                + " ms, findRoutes=" + timings.findRoutesMs + " ms (" + routes.size() + " routes)");
        return false;

    }

    private List<Route> sortByNumberOfStops(List<Route> routes) {
        routes.sort((o1, o2) -> Integer.compare(o2.getStopPoints().size(), o1.getStopPoints().size()));
        return routes;
    }

    /**
     * Compares a route to a list of otherRoutes and sort otherRoutes.
     *      Sort is done by the number of matching points in the base route.
     *      otherRoute having the maximum number of points in baseRoute will be first
     *      otherRoute having the minimum number of points in baseRoute will be least
     * @param baseRoute
     *      the route that will be compared to otherRoutes
     * @param otherRoutes
     *      the list of routes to sort
     * @return
     *      an ordered list of routes
     */
    private List<Route> generateOrderedListBySimilarity(Route baseRoute, List<Route> otherRoutes) {
        List<Route> orderedRoutes = new ArrayList<>();
        Map<Route, Long> similarityMap = new HashMap<>();
        for (Route otherRoute : otherRoutes) {
            similarityMap.put(otherRoute, countSimilarity(baseRoute, otherRoute));
        }

        List<Map.Entry<Route, Long>> list = new ArrayList<>(similarityMap.entrySet());

        list.sort((o1, o2) -> o2.getValue().compareTo(o1.getValue()));

        for (Map.Entry<Route, Long> entry : list) {
            orderedRoutes.add(entry.getKey());
        }

        return orderedRoutes;
    }

    /**
     * Count the number of points in otherRoute that exist in baseRoute
     * @param baseRoute
     *      the base route
     * @param otherRoute
     *      the route for which we need to count the points
     * @return
     *      the number of points existing in baseRoute
     */
    private Long countSimilarity(Route baseRoute, Route otherRoute) {

        List<String> baseRoutePoints = baseRoute.getRoutePoints().stream()
                                            .map(routePoint -> routePoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId())
                                            .collect(Collectors.toList());

        List<String> otherRoutePoints = otherRoute.getRoutePoints().stream()
                                            .map(routePoint -> routePoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId())
                                             .collect(Collectors.toList());


        return otherRoutePoints.stream()
                .filter(baseRoutePoints::contains)
                .count();

    }

    /**
     * Check if a route can be merged into another route. If
     * @param currentRouteTryingToMerge is this the current route I'm trying to merge ?
     * @param otherRoute yep, and this is the other route
     * @return true if rouge merged, false otherwise
     */
    private boolean checkAndMergeIfPossible(Route currentRouteTryingToMerge, Route otherRoute, MergeTimings timings) {

        if (areRoutesCompatibles(otherRoute, currentRouteTryingToMerge)) {
            mergeAndComplete(otherRoute, currentRouteTryingToMerge, timings);
            // a merge has been done. Loop can be stopped
            return true;
        }

        if (areRoutesCompatibles(currentRouteTryingToMerge, otherRoute)) {
            mergeAndComplete(currentRouteTryingToMerge, otherRoute, timings);
            // a merge has been done. Loop can be stopped
            return true;
        }

        //no merge has been done
        return false;

    }

    private void mergeAndComplete(Route fromRoute, Route destinationRoute, MergeTimings timings) {
        long start = System.nanoTime();
        mergeRoutes(fromRoute, destinationRoute, timings);
        timings.mergeMs = elapsedMs(start);
        start = System.nanoTime();
        completeRouteInformations(destinationRoute);
        timings.completeMs = elapsedMs(start);
    }

    /**
     * Merge points from fromRoute into destinationRoute
     * Update points in journeyPatterns
     * @param fromRoute
     * 		the route from which points must be moved to destinationRoute, and then be deleted
     * @param destinationRoute
     * 		the route that will hold all data from the 2 routes
     */
    private void mergeRoutes(Route fromRoute, Route destinationRoute, MergeTimings timings) {
        long start = System.nanoTime();
        log.info("lineId :" + fromRoute.getLine().getId() + " direction:" + fromRoute.getDirection().toString());
        log.info("Merging route : " + generateRoutePathLog(fromRoute));
        log.info("into route : " + generateRoutePathLog(destinationRoute));

        // creating a new list to avoid dirty data issues when modifing the route we are looping on
        List<StopPoint> pointListFromRoute = new ArrayList<>(fromRoute.getStopPoints());

        Integer previousPosition = null;
        // new stop point id by replaced stop point id, applied to vehicle journey at stops in one UPDATE
        Map<Long, Long> newStopPointIdByOldId = new HashMap<>();


        for (StopPoint currentFromStopPoint : pointListFromRoute) {
            List<String> fromSuccessors = getSuccessors(fromRoute, currentFromStopPoint.getPosition());
            Optional<StopPoint> toStopPointOpt = findStopPointInRoute(destinationRoute, currentFromStopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId(), fromSuccessors, previousPosition);
            StopPoint toStopPoint;


            if (toStopPointOpt.isPresent()) {
                toStopPoint = toStopPointOpt.get();
                replaceStopPoint(fromRoute, currentFromStopPoint, toStopPoint);
                newStopPointIdByOldId.put(currentFromStopPoint.getId(), toStopPoint.getId());
                previousPosition = toStopPoint.getPosition();
            } else {
                int targetPosition = previousPosition == null ? 0 : previousPosition + 1;
                shiftSuccessors(destinationRoute, targetPosition);

                insertPointInRoute(destinationRoute, currentFromStopPoint, targetPosition);
                previousPosition = targetPosition;
            }
        }


        timings.stopPointsMs = elapsedMs(start);
        timings.nbStopPoints = pointListFromRoute.size();
        timings.nbReplacedStopPoints = newStopPointIdByOldId.size();

        // Must run before the deletion of fromRoute stop points is flushed (FK on delete cascade on vehicle_journey_at_stops)
        start = System.nanoTime();
        timings.nbVjasUpdated = vehicleJourneyAtStopDAO.replaceStopPoints(newStopPointIdByOldId);
        timings.vjasUpdateMs = elapsedMs(start);

        // After all stop points have been replaced in journey patterns of fromRoute, all journey patterns can be moved to destinationRoute

        List<JourneyPattern> journeyPatternsToMove = new ArrayList<>(fromRoute.getJourneyPatterns());

        journeyPatternsToMove.forEach(journeyPattern -> journeyPattern.setRoute(destinationRoute));
        start = System.nanoTime();
        timings.nbVjUpdated = vehicleJourneyDAO.updateRouteOfJourneyPatterns(journeyPatternsToMove.stream().map(JourneyPattern::getId).collect(Collectors.toList()), destinationRoute.getId());
        timings.vjUpdateMs = elapsedMs(start);
        timings.nbJourneyPatterns = journeyPatternsToMove.size();

        destinationRoute.getStopPoints().sort(STOP_POINT_POSITION_COMPARATOR);
        log.info("new route : " + generateRoutePathLog(destinationRoute));

        fromRoute.getStopPoints().clear();
        fromRoute.getRoutePoints().clear();
        fromRoute.getJourneyPatterns().clear();
        routeDAO.delete(fromRoute);
    }

    /**
     * Generates a string that represent the path
     * @param route
     * 	the route for which the
     * @return
     * 	a string with all stops (A-B-C)
     */
    private String generateRoutePathLog(Route route) {
        StringBuilder tmpPath = new StringBuilder();
        for (StopPoint stopPoint : route.getStopPoints()) {
            tmpPath.append(stopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObject().getObjectId().split(":")[2]).append(",");
        }
        String completePath = tmpPath.toString();
        if (completePath.endsWith(",")) {
            completePath = completePath.substring(0, completePath.length() - 1);
        }

        return completePath;
    }

    /**
     * Execute a shift for all stopPoints located ON OR AFTER newPointPosition
     * e.g. : Route : A(0)-B(1)-C(2)
     * 			After shifting successors with newPointPosition=1 => A(0)-B(2)-C(3)
     * @param route
     * 		route on which the shift must be made
     * @param newPointPosition
     * 		the starting position from which the shift must be made
     */
    private void shiftSuccessors(Route route, int newPointPosition) {
        route.getStopPoints().stream()
                .filter(stopPoint -> stopPoint.getPosition() >= newPointPosition)
                .forEach(stopPoint -> stopPoint.setPosition(stopPoint.getPosition() + 1));

    }

    /**
     * Insert a point in a route, on a given position
     * @param destinationRoute
     * 	the route on which the insertion must be done
     * @param stopPointToMove
     * 	the stop point to insert
     * @param targetPositionInDestinationRoute
     * 	the position on which the stopPoint must be inserted
     */
    private void insertPointInRoute(Route destinationRoute, StopPoint stopPointToMove, Integer targetPositionInDestinationRoute) {
        stopPointToMove.setPosition(targetPositionInDestinationRoute);
        stopPointToMove.setRoute(destinationRoute);
    }

    /**
     * Replace a stopPoint by another, on each journey patterns of a route
     * @param route
     * 	the route on which the replacement  must be done
     * @param oldStopPoint
     * 	the stopPoint to replace
     * @param newStopPoint
     * 	the new stopPoint
     */
    private void replaceStopPoint(Route route, StopPoint oldStopPoint, StopPoint newStopPoint) {
        route.getJourneyPatterns().forEach(journeyPattern -> replaceStopPoint(journeyPattern, oldStopPoint, newStopPoint));
    }

    /**
     * Replace a stopPoint by another, in a journey pattern
     * @param journeyPattern
     * 	the journeyPattern on which the replacement must be done
     * @param oldStopPoint
     * 	the stopPoint to replace
     * @param newStopPoint
     * 	the new stopPoint
     */
    private void replaceStopPoint(JourneyPattern journeyPattern, StopPoint oldStopPoint, StopPoint newStopPoint) {

        List<StopPoint> resultList = new ArrayList<>();

        for (StopPoint stopPoint : journeyPattern.getStopPoints()) {
            if (stopPoint.equals(oldStopPoint)) {
                resultList.add(newStopPoint);
            } else {
                resultList.add(stopPoint);
            }
        }
        journeyPattern.getStopPoints().clear();
        journeyPattern.getStopPoints().addAll(resultList);

        if (journeyPattern.getDepartureStopPoint().equals(oldStopPoint)) {
            journeyPattern.setDepartureStopPoint(newStopPoint);
        }

        if (journeyPattern.getArrivalStopPoint().equals(oldStopPoint)) {
            journeyPattern.setArrivalStopPoint(newStopPoint);
        }

        replaceStopPointInRouteSections(journeyPattern, oldStopPoint, newStopPoint);
    }

    private void replaceStopPointInRouteSections(JourneyPattern journeyPattern, StopPoint oldStopPoint, StopPoint newStopPoint) {

        for (RouteSection routeSection : journeyPattern.getRouteSections()) {

            if(routeSection.getFromScheduledStopPoint().equals(oldStopPoint.getScheduledStopPoint())){
                routeSection.setFromScheduledStopPoint(newStopPoint.getScheduledStopPoint());
            }

            if (routeSection.getToScheduledStopPoint().equals(oldStopPoint.getScheduledStopPoint())){
                routeSection.setToScheduledStopPoint(newStopPoint.getScheduledStopPoint());
            }

        }

    }

    /**
     * Search a point in route
     * recovered point must match the following conditions:
     * - stopAreaId of the stopPoint must match stopAreaId given as parameter
     * - all successors of the point must be either not existing or after the stopPoint
     * @param route
     * 	the route to read
     * @param stopAreaId
     * 	the stopArea id that must match with stopPoint stop area id
     * @param successors
     * 	the successors that must be located after the stopPoint (or not existing)
     * @param previousPosition
     * 	 position of the previous point
     * @return stop point if found
     */
    private Optional<StopPoint> findStopPointInRoute(Route route, String stopAreaId, List<String> successors, Integer previousPosition) {

        for (StopPoint destinationStopPoint : route.getStopPoints()) {
            String destinationStopArea = destinationStopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId();
            if (!destinationStopArea.equals(stopAreaId) || (previousPosition != null && previousPosition > destinationStopPoint.getPosition())) {
                // the current stop point in destination route, does not match the searched stopAreaId. Moving to next one
                // OR
                // the current stop point is before the previously inserted stopPoint. we need to find another one
                continue;
            }


            if (checkSuccessors(route, destinationStopPoint.getPosition(), successors)) {
                // the current stop point in destination route matches with stopAreaId, and all successors from fromRoute are located after. It is the good one
                return Optional.of(destinationStopPoint);
            }
        }

        // no stop point has been found matching the constraints
        return Optional.empty();
    }

    /**
     * Check if route1 can be merged into destinationRoute
     * @param fromRoute
     * 		the first route
     * @param destinationRoute
     * 		the second route
     * @return
     * 		true : fromRoute can be merged into destinationRoute
     * 	    false: fromRoute cannot be merged into destinationRoute
     */
    private boolean areRoutesCompatibles(Route fromRoute, Route destinationRoute) {


        for (StopPoint stopPoint : fromRoute.getStopPoints()) {

            List<String> successors = getSuccessors(fromRoute, stopPoint.getPosition());
            if (!checkSuccessors(destinationRoute, stopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId(), successors)) {
                log.warn("incompatibles routes. from:" + fromRoute.getId() + " destRoute : " + destinationRoute.getId());
                log.warn("stopPoint:" + stopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId());
                log.warn("fromRoute:" + generateRoutePathLog(fromRoute));
                log.warn("destinationRoute:" + generateRoutePathLog(destinationRoute));
                log.warn("--------------------------------------------------------------");
                return false;
            }
        }
        return true;
    }

    /**
     * Checks, in the route,  for each item in the list of successors is either:
     *  - not existing in the refRoute  (it means the point is a new point and is not a problem)
     *  - located after the startStopAreaId
     *
     * @param route
     * 		the route to read
     * @param startStopAreaId
     * 		stopArea from which the search begins
     * @param successors
     * 		list of stopAreas to check
     * @return
     * 		true : all incoming successors are corrects
     * 	    false : problem : one of the successor is existing in ref route but not after stopAreaId
     *
     */
    private boolean checkSuccessors(Route route, String startStopAreaId, List<String> successors) {

        for (StopPoint stopPoint : route.getStopPoints()) {
            String currentStopAreaId = stopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId();
            if (!currentStopAreaId.equals(startStopAreaId)) {
                continue;
            }

            return checkSuccessors(route, stopPoint.getPosition(), successors);
        }
        return true;
    }

    /**
     * Checks, in the route,  for each item in the list of successors is either:
     *  - not existing in the refRoute  (it means the point is a new point and is not a problem)
     *  - located after the startPosition
     *  e.g. : Route : A-B-C/  startPosition : 0/  successors : C-B-E  => true (because B and C are after position 0 and E is not existing
     *  e.g. : Route : A-B-C/  startPosition : 2/  successors : B-E  => false (because B exists and the route but is not after position 2)
     *
     * @param route
     * 		the route to read
     * @param startPosition
     * 		start position after which all successors must be existing
     * @param incomingSuccessorsToCheck
     * 		list of stopAreas to check
     * @return
     * 		true : all incoming successors are corrects
     * 	    false : problem : one of the successor is existing in ref route but not after startPosition
     *
     */
    private boolean checkSuccessors(Route route, Integer startPosition, List<String> incomingSuccessorsToCheck) {


        List<String> routeRefSuccessors = route.getStopPoints().stream()
                .filter(stopPoint -> stopPoint.getPosition() > startPosition)
                .map(stopPoint -> stopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId())
                .collect(Collectors.toList());


        for (String incomingStopArea : incomingSuccessorsToCheck) {
            if (isStopAreaUsedInRoute(route, incomingStopArea) && !routeRefSuccessors.contains(incomingStopArea)) {
                // incoming stopArea is existing in routeRef but is not after startPosition. It means there is an inversion between the 2 routes. They are incompatible
                return false;
            }
        }
        return true;
    }

    /**
     * Checks if a stopArea is used or not in a route
     * @param route
     * 		the route to read
     * @param stopAreaId
     * 		the stopAreaId to search
     * @return
     * 		true : the stopAreaId is used in the route
     * 		false : the stopAreaId is not used in the route
     */
    private boolean isStopAreaUsedInRoute(Route route, String stopAreaId) {
        return route.getStopPoints().stream()
                .anyMatch(stopPoint -> stopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId().equals(stopAreaId));
    }

    /**
     * Read a route and build a list of successors, after the position given as parameter
     * @param route
     * 		the route to read
     * @param currentPosition
     * 		the current position after which successors must be returned
     * @return
     * 		a list of successors
     */
    private List<String> getSuccessors(Route route, Integer currentPosition) {
        String currentStopAreaId = route.getStopPoints().stream()
                .filter(stopPoint -> stopPoint.getPosition().equals(currentPosition))
                .findFirst()
                .get()
                .getScheduledStopPoint()
                .getContainedInStopAreaRef()
                .getObjectId();


        return route.getStopPoints().stream()
                .filter(stopPoint -> stopPoint.getPosition() > currentPosition && !stopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId().equals(currentStopAreaId))
                .map(stopPoint -> stopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObjectId())
                .collect(Collectors.toList());
    }

    /**
     * Complete routePoints in a route
     * @param route
     *  the route that must be filled
     */
    private void completeRouteInformations(Route route) {

        route.getStopPoints().sort(STOP_POINT_POSITION_COMPARATOR);

        if (!route.getStopPoints().isEmpty()) {
            StopPoint firstStopPoint = route.getStopPoints().get(0);
            StopPoint lastStopPoint = route.getStopPoints().get(route.getStopPoints().size() - 1);

            if (firstStopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObject() != null && lastStopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObject() != null) {
                String first = firstStopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObject().getName();
                String last = lastStopPoint.getScheduledStopPoint().getContainedInStopAreaRef().getObject().getName();
                route.setName(first + " -> " + last);
            }

        }




        // Create route point from first and last stop point on route
        StopPoint firstStopPoint = route.getStopPoints().get(0);
        StopPoint lastStopPoint = route.getStopPoints().get(route.getStopPoints().size() - 1);

        if (route.getRoutePoints().isEmpty() || !route.getRoutePoints().get(0).getScheduledStopPoint().equals(firstStopPoint.getScheduledStopPoint())) {
            route.getRoutePoints().add(createRoutePointFromStopPoint(firstStopPoint));
        }

        if (route.getRoutePoints().isEmpty() || route.getRoutePoints().size() < 2 || !route.getRoutePoints().get(1).getScheduledStopPoint().equals(lastStopPoint.getScheduledStopPoint())) {
            route.getRoutePoints().add(createRoutePointFromStopPoint(lastStopPoint));
        }

        route.setFilled(true);

    }

    /**
     * Creates a routePoint from a stopPoint
     *
     * @param stopPoint the stop point
     * @return a new routePoint
     */
    private RoutePoint createRoutePointFromStopPoint(StopPoint stopPoint) {

        String objectId = stopPoint.objectIdPrefix() + ":RoutePoint:" + stopPoint.objectIdSuffix();
        RoutePoint routePoint = routePointDAO.findByObjectId(objectId);
        if (routePoint != null) {
            return routePoint;
        }

        RoutePoint firstRoutePoint = new RoutePoint();
        firstRoutePoint.setObjectId(objectId);
        firstRoutePoint.setScheduledStopPoint(stopPoint.getScheduledStopPoint());
        firstRoutePoint.setFilled(true);
        return firstRoutePoint;
    }

    /**
     * Read all routes existing in DB and build a map to associate a line id with all directions availables
     * e.g :
     * 		1 -> A, R
     * 		2 -> A
     * 	    3 -> ClockWise
     */
    private void buildLineDirectionsMap() {
        List<Route> routeList = routeDAO.findAll();

        for (Route route : routeList) {

            Long lineId = route.getLine().getId();
            PTDirectionEnum direction = route.getDirection();

            Set<PTDirectionEnum> directionSet;
            if (lineDirections.containsKey(lineId)) {
                directionSet = lineDirections.get(lineId);
            } else {
                directionSet = new HashSet<>();
                lineDirections.put(lineId, directionSet);
            }
            directionSet.add(direction);
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /**
     * Durations of the steps of one merge, logged to find where the time goes.
     * Hibernate auto-flushes run inside the queries, so their time is counted in the step that runs the query.
     */
    private static class MergeTimings {
        long findRoutesMs;
        long mergeMs;
        long stopPointsMs;
        long vjasUpdateMs;
        long vjUpdateMs;
        long completeMs;
        long totalMs;
        int nbStopPoints;
        int nbReplacedStopPoints;
        int nbJourneyPatterns;
        int nbVjasUpdated;
        int nbVjUpdated;

        @Override
        public String toString() {
            long searchMs = totalMs - findRoutesMs - mergeMs - completeMs;
            long otherMergeMs = mergeMs - stopPointsMs - vjasUpdateMs - vjUpdateMs;
            return "total=" + totalMs + " ms"
                    + ", findRoutes=" + findRoutesMs + " ms"
                    + ", search(compatibility)=" + searchMs + " ms"
                    + ", merge=" + mergeMs + " ms [stopPoints=" + stopPointsMs + " ms (" + nbStopPoints + " points, " + nbReplacedStopPoints + " replaced)"
                    + ", vjasUpdate=" + vjasUpdateMs + " ms (" + nbVjasUpdated + " rows)"
                    + ", vjUpdate=" + vjUpdateMs + " ms (" + nbVjUpdated + " rows, " + nbJourneyPatterns + " journey patterns)"
                    + ", other=" + otherMergeMs + " ms]"
                    + ", completeRoute=" + completeMs + " ms";
        }
    }

    public static class DefaultCommandFactory extends CommandFactory {

        @Override
        protected Command create(InitialContext context) throws IOException {
            Command result = null;
            try {
                String name = "java:app/mobi.chouette.exchange.gtfs/" + COMMAND;
                result = (Command) context.lookup(name);
            } catch (NamingException e) {
                // try another way on test context
                String name = "java:module/" + COMMAND;
                try {
                    result = (Command) context.lookup(name);
                } catch (NamingException e1) {
                    log.error(e);
                }
            }
            return result;
        }
    }
    static {
        CommandFactory.factories.put(RouteMergerCommand.class.getName(), new DefaultCommandFactory());
    }
}
