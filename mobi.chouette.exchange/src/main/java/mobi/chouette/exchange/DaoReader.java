package mobi.chouette.exchange;

import mobi.chouette.dao.CompanyDAO;
import mobi.chouette.dao.GroupOfLineDAO;
import mobi.chouette.dao.LineDAO;
import mobi.chouette.dao.NetworkDAO;
import mobi.chouette.model.Company;
import mobi.chouette.model.GroupOfLine;
import mobi.chouette.model.Line;
import mobi.chouette.model.Network;
import mobi.chouette.exchange.parameters.AbstractExportParameter.ExportScopeItem;

import org.apache.commons.lang3.StringUtils;

import javax.ejb.EJB;
import javax.ejb.Stateless;
import javax.ejb.TransactionAttribute;
import javax.ejb.TransactionAttributeType;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Stateless 
public class DaoReader {

	@EJB 
	protected LineDAO lineDAO;

	@EJB 
	protected NetworkDAO ptNetworkDAO;

	@EJB 
	protected CompanyDAO companyDAO;

	@EJB 
	protected GroupOfLineDAO groupOfLineDAO;


	@TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
	public Set<Long> loadLines(String type, List<Long> ids, boolean exportAllLines) {
		List<Line> lines = new ArrayList<>();
		if (exportAllLines) {
			lines.addAll(lineDAO.findAll());
		} else {
            switch (type) {
                case "line":
                    lines.addAll(lineDAO.findAll(ids));
                    break;
                case "network": {
                    List<Network> list = ptNetworkDAO.findAll(ids);
                    for (Network ptNetwork : list) {
                        lines.addAll(ptNetwork.getLines());
                    }
                    break;
                }
                case "company": {
                    List<Company> list = companyDAO.findAll(ids);
                    for (Company company : list) {
                        lines.addAll(company.getLines());
                    }
                    break;
                }
                case "group_of_line": {
                    List<GroupOfLine> list = groupOfLineDAO.findAll(ids);
                    for (GroupOfLine groupOfLine : list) {
                        lines.addAll(groupOfLine.getLines());
                    }
                    break;
                }
            }
		}

		// ordonnancement des lignes
		return lines.stream()
					 .filter(line -> line.getSupprime().equals(false))
				     .sorted(new LineComparator())
				     .map(Line::getId)
				     .collect(Collectors.toCollection(LinkedHashSet::new));
	}

	/**
	 * Lignes actives de l'espace courant couvertes par le périmètre : celles des réseaux entiers et les lignes isolées.
	 */
	@TransactionAttribute(TransactionAttributeType.REQUIRES_NEW)
	public Set<Long> loadScopeLines(List<ExportScopeItem> scope) {
		Set<String> networkObjectIds = scope.stream().map(ExportScopeItem::getNetworkObjectId).filter(StringUtils::isNotEmpty).collect(Collectors.toSet());
		Set<String> lineObjectIds = scope.stream().map(ExportScopeItem::getLineObjectId).filter(StringUtils::isNotEmpty).collect(Collectors.toSet());

		return lineDAO.findNotDeleted().stream()
				.filter(line -> lineObjectIds.contains(line.getObjectId())
						|| (line.getNetwork() != null && networkObjectIds.contains(line.getNetwork().getObjectId())))
				.map(Line::getId)
				.collect(Collectors.toSet());
	}

}
