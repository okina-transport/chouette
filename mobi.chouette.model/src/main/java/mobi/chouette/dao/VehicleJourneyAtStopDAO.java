package mobi.chouette.dao;

import mobi.chouette.model.VehicleJourneyAtStop;

import java.util.List;
import java.util.Map;

public interface VehicleJourneyAtStopDAO extends GenericDAO<VehicleJourneyAtStop> {

    int deleteByVehicleJourneyObjectIds(List<String> vjObjectIds);

    void copy(String data);

    /**
     * Replace stop points by other ones in all vehicle journey at stops (bulk SQL update)
     * @param newStopPointIdByOldId new stop point id, by old stop point id
     * @return number of updated rows
     */
    int replaceStopPoints(Map<Long, Long> newStopPointIdByOldId);

}
