package mobi.chouette.dao.iev;

import mobi.chouette.model.iev.ThSmGeneration;

import javax.ejb.Stateless;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import java.time.LocalDateTime;
import java.util.List;

@Stateless
public class ThSmGenerationDAO extends GenericDAOImpl<ThSmGeneration> {

	public ThSmGenerationDAO() {
		super(ThSmGeneration.class);
	}

	@PersistenceContext(unitName = "iev")
	public void setEntityManager(EntityManager em) {
		this.em = em;
	}

	@TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
	public ThSmGeneration createRunning(String dataset, ThSmGeneration.ORIGIN origin, String correlationId, String username) {
		ThSmGeneration generation = new ThSmGeneration();
		generation.setDataset(dataset);
		generation.setOrigin(origin);
		generation.setCorrelationId(correlationId);
		generation.setUsername(username);
		generation.setStatus(ThSmGeneration.STATUS.RUNNING);
		generation.setStarted(LocalDateTime.now());
		em.persist(generation);
		return generation;
	}

	@TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
	public void finish(Long id, ThSmGeneration.STATUS status, Long rowCount, long durationMs, String error) {
		ThSmGeneration generation = em.find(ThSmGeneration.class, id);
		generation.setStatus(status);
		generation.setRowCount(rowCount);
		generation.setDurationMs(durationMs);
		generation.setError(error);
		generation.setEnded(LocalDateTime.now());
	}

	@TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
	public int failAllRunning(String error) {
		return em.createQuery("UPDATE ThSmGeneration g SET g.status = :failed, g.error = :error, g.ended = :ended WHERE g.status = :running")
				.setParameter("failed", ThSmGeneration.STATUS.FAILED)
				.setParameter("error", error)
				.setParameter("ended", LocalDateTime.now())
				.setParameter("running", ThSmGeneration.STATUS.RUNNING)
				.executeUpdate();
	}

	public boolean isRunning(String dataset) {
		return em.createQuery("SELECT COUNT(g) FROM ThSmGeneration g WHERE g.dataset = :dataset AND g.status = :status", Long.class)
				.setParameter("dataset", dataset)
				.setParameter("status", ThSmGeneration.STATUS.RUNNING)
				.getSingleResult() > 0;
	}

	public ThSmGeneration findLastByDataset(String dataset) {
		List<ThSmGeneration> result = em.createQuery("SELECT g FROM ThSmGeneration g WHERE g.dataset = :dataset ORDER BY g.started DESC", ThSmGeneration.class)
				.setParameter("dataset", dataset)
				.setMaxResults(1)
				.getResultList();
		return result.isEmpty() ? null : result.get(0);
	}

	@Override
	public void clear() {
		em.clear();
	}
}
