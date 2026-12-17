package mobi.chouette.dao;

import lombok.extern.log4j.Log4j;
import mobi.chouette.model.VehicleJourneyAtStop;
import org.apache.commons.collections4.CollectionUtils;
import org.hibernate.Session;
import org.hibernate.query.NativeQuery;
import org.jboss.jca.adapters.jdbc.WrappedConnection;
import org.postgresql.PGConnection;

import javax.ejb.Stateless;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import java.io.IOException;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

@Log4j
@Stateless
public class VehicleJourneyAtStopDAOImpl extends GenericDAOImpl<VehicleJourneyAtStop> implements VehicleJourneyAtStopDAO {

    // Max nb of lines that will be sent to copyIn command at once
    private final int MAX_NB_OF_LINES = 1000;
    // Max nb of stop point replacements in one UPDATE (2 bind parameters each)
    private static final int MAX_NB_OF_REPLACEMENTS = 1000;
    private String[] linesToCopy;

    public VehicleJourneyAtStopDAOImpl() {
        super(VehicleJourneyAtStop.class);
    }

    @PersistenceContext(unitName = "referential")
    public void setEntityManager(EntityManager em) {
        this.em = em;
    }

    @Override
    public VehicleJourneyAtStop findByObjectId(String objectId) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int deleteByVehicleJourneyObjectIds(List<String> vehicleJourneyObjectIds) {
        if (CollectionUtils.isEmpty(vehicleJourneyObjectIds)) {
            log.info("No vjas to delete");
            return 0;
        }
        log.info("Delete vjas started");
        int nbVjasDeleted = em.createNativeQuery(
                        "delete from vehicle_journey_at_stops where vehicle_journey_id in (select id from " +
                                "vehicle_journeys where objectid in (:objectIds))")
                .setParameter("objectIds", vehicleJourneyObjectIds)
                .executeUpdate();
        log.info(String.format("Deleted %d vjas", nbVjasDeleted));
        log.info("Delete vjas finished");
        return nbVjasDeleted;
    }

    @Override
    public int replaceStopPoints(Map<Long, Long> newStopPointIdByOldId) {
        if (newStopPointIdByOldId == null || newStopPointIdByOldId.isEmpty()) {
            return 0;
        }
        List<Map.Entry<Long, Long>> replacements = new ArrayList<>(newStopPointIdByOldId.entrySet());
        int nbUpdated = 0;
        for (int start = 0; start < replacements.size(); start += MAX_NB_OF_REPLACEMENTS) {
            nbUpdated += replaceStopPoints(replacements.subList(start, Math.min(start + MAX_NB_OF_REPLACEMENTS, replacements.size())));
        }
        return nbUpdated;
    }

    /**
     * One UPDATE for all replacements (one scan of vehicle_journey_at_stops, which has no index on stop_point_id).
     * Only generated parameter names are concatenated in the SQL: ids are bound as parameters.
     */
    private int replaceStopPoints(List<Map.Entry<Long, Long>> replacements) {
        StringJoiner values = new StringJoiner(", ");
        for (int i = 0; i < replacements.size(); i++) {
            values.add("(:old" + i + ", :new" + i + ")");
        }
        NativeQuery<?> query = em.createNativeQuery("UPDATE vehicle_journey_at_stops vjas SET stop_point_id = m.new_id"
                        + " FROM (VALUES " + values + ") AS m(old_id, new_id)"
                        + " WHERE vjas.stop_point_id = m.old_id")
                .unwrap(NativeQuery.class)
                // only vehicle_journey_at_stops is modified: avoids evicting the whole second level cache and flushing the whole session
                .addSynchronizedEntityClass(VehicleJourneyAtStop.class);
        for (int i = 0; i < replacements.size(); i++) {
            query.setParameter("old" + i, replacements.get(i).getKey());
            query.setParameter("new" + i, replacements.get(i).getValue());
        }
        return query.executeUpdate();
    }

    @Override
    public void copy(final String data) {
        log.info("Vjas copy started");

        Session session = em.unwrap(Session.class);

        session.doWork(connection -> {
            linesToCopy = data.split("\n");
            StringBuilder currentBatchOfLines = null;
            int nbOfLinesInBatch = 0;

            for (String s : linesToCopy) {
                if (!s.isEmpty()) {
                    if (currentBatchOfLines != null) {
                        currentBatchOfLines.append(s).append("\n");
                    } else {
                        currentBatchOfLines = new StringBuilder(s + "\n");
                    }
                    nbOfLinesInBatch++;
                }

                if (nbOfLinesInBatch == MAX_NB_OF_LINES) {
                    launchCopy(connection, currentBatchOfLines.toString());
                    currentBatchOfLines = null;
                    nbOfLinesInBatch = 0;
                }
            }

            if (currentBatchOfLines != null) {
                launchCopy(connection, currentBatchOfLines.toString());
            }

            log.info("Vjas copy finished");
        });
    }

    @TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
    public void launchCopy(Connection connection, String currentBatchOfLines) throws SQLException {

        try {
            StringReader from = new StringReader(currentBatchOfLines);

            PGConnection pgConnection = (PGConnection) ((WrappedConnection) connection).getUnderlyingConnection();
            org.postgresql.copy.CopyManager manager = pgConnection.getCopyAPI();
            String copyStatement = "COPY vehicle_journey_at_stops(" + "objectid, object_version, creation_time, creator_id, " + "vehicle_journey_id, stop_point_id, " + "arrival_time, departure_time, " + "arrival_day_offset, departure_day_offset, boardingalightingpossibility)" + " FROM STDIN WITH DELIMITER '|'";

            manager.copyIn(copyStatement, from);


        } catch (IOException e) {
            log.error("Error while vjas copy");
            log.error(e);
        }
    }

}
