package mobi.chouette.model.iev;

import lombok.Data;
import lombok.EqualsAndHashCode;

import javax.persistence.*;
import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

@EqualsAndHashCode(of = { "id" })
@Entity
@Table(name = "th_sm_generation", indexes = {@Index(name = "i_th_sm_generation_dataset_started", columnList = "dataset,started")})
@Data
public class ThSmGeneration implements Serializable {

	@Serial
    private static final long serialVersionUID = 1L;

	public enum ORIGIN {
		ISHTAR, CRON, TRANSFER
	}

	public enum STATUS {
		RUNNING, OK, FAILED
	}

	@Id
	@SequenceGenerator(name = "th_sm_generation_seq", sequenceName = "th_sm_generation_seq", allocationSize = 1)
	@GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "th_sm_generation_seq")
	@Column(name = "id", nullable = false)
	private Long id;

	@Column(name = "dataset", nullable = false)
	private String dataset;

	@Enumerated(EnumType.STRING)
	@Column(name = "origin", nullable = false)
	private ORIGIN origin;

	@Column(name = "correlation_id")
	private String correlationId;

	@Column(name = "username")
	private String username;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false)
	private STATUS status;

	@Column(name = "row_count")
	private Long rowCount;

	@Column(name = "duration_ms")
	private Long durationMs;

	@Column(name = "error", columnDefinition = "TEXT")
	private String error;

	@Column(name = "started", nullable = false)
	private LocalDateTime started;

	@Column(name = "ended")
	private LocalDateTime ended;
}
