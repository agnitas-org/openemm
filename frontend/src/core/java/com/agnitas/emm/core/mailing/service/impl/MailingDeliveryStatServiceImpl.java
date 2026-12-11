/*

    Copyright (C) 2006-2026 AGNITAS AG (https://www.agnitas.org)

    This program is free software: you can redistribute it and/or modify it under the terms of the GNU Affero General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
    This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.
    You should have received a copy of the GNU Affero General Public License along with this program. If not, see <https://www.gnu.org/licenses/#AGPL>.

*/

package com.agnitas.emm.core.mailing.service.impl;

import java.util.Date;

import com.agnitas.beans.DeliveryStat;
import com.agnitas.beans.MaildropEntry;
import com.agnitas.beans.impl.MailingBackendLog;
import com.agnitas.dao.DeliveryStatDao;
import com.agnitas.dao.MailingDao;
import com.agnitas.emm.common.MailingType;
import com.agnitas.emm.core.maildrop.MaildropGenerationStatus;
import com.agnitas.emm.core.maildrop.MaildropStatus;
import com.agnitas.emm.core.mailing.enums.DeliveryStatus;
import com.agnitas.emm.core.mailing.service.MailingDeliveryStatService;
import com.agnitas.emm.core.mailing.service.MailingService;
import com.agnitas.emm.core.mailing.service.MailingStopService;
import com.agnitas.util.DateUtilities;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Service;

@Service
public class MailingDeliveryStatServiceImpl implements MailingDeliveryStatService {

    private static final Logger logger = LogManager.getLogger(MailingDeliveryStatServiceImpl.class);

    private final DeliveryStatDao deliveryStatDao;
	private final MailingService mailingService;
    private final MailingDao mailingDao;
    private final MailingStopService mailingStopService;

    public MailingDeliveryStatServiceImpl(
			DeliveryStatDao deliveryStatDao,
			MailingService mailingService,
			MailingDao mailingDao,
			MailingStopService mailingStopService
	) {
        this.deliveryStatDao = deliveryStatDao;
        this.mailingService = mailingService;
        this.mailingDao = mailingDao;
        this.mailingStopService = mailingStopService;
    }

	@Override
	public int getSentMails(int maildropId) {
		return deliveryStatDao.getSentMails(maildropId);
	}

	@Override
    public DeliveryStat getDeliveryStats(int companyID, int mailingID, MailingType mailingType) {
        if (mailingService.isPostMailing(mailingID, companyID)) {
        	DeliveryStat deliveryStatistic = new DeliveryStat();
			deliveryStatistic.setTotalMails(deliveryStatDao.getTotalMails(mailingID));
			deliveryStatistic.setCancelable(false);
			deliveryStatistic.setStopped(false);
			deliveryStatistic.setResumable(false);
	        return deliveryStatistic;
    	} else {
            DeliveryStat deliveryStatistic = new DeliveryStat();

	        deliveryStatistic.setTotalMails(deliveryStatDao.getTotalMails(mailingID));
	        deliveryStatistic.setCancelable(mailingStopService.canStopMailing(companyID, mailingID));
	        deliveryStatistic.setStopped(mailingStopService.isStopped(companyID, mailingID));

	        if(deliveryStatistic.isStopped()) {
	        	final Date deliveryPauseDate = mailingStopService.getDeliveryPauseDate(companyID, mailingID);
	        	final boolean isResumable;
	        	if(deliveryPauseDate == null) {
	        		isResumable = false;
	        	} else {
	        		isResumable = DateUtilities.addDaysToDate(new Date(), -2).before(deliveryPauseDate);
				}
	        	deliveryStatistic.setResumable(isResumable);
			}

	        int statusID = 0;
	        // -------------------------------------- last thing backend did for this mailing:
	        try {
	            MaildropEntry maildropStatus = deliveryStatDao.getLastMaildropStatus(mailingID);

	            if (maildropStatus != null) {
	                if (maildropStatus.getGenStatus() > 0) {
	                    deliveryStatistic.setLastType(String.valueOf(maildropStatus.getStatus()));
	                } else {
	                    deliveryStatistic.setStatus(DeliveryStatus.SCHEDULED);
	                }
	                statusID = maildropStatus.getId();
	            }
	        } catch (Exception e) {
	            return null;
	        }

	        // ----------------------------------------- how many mails in last admin/test backend action?
	        boolean lastBackend;
	        try {
	            MailingBackendLog mailingBackendLog = deliveryStatDao.getLastMailingBackendLog(statusID);
	            if (mailingBackendLog != null) {
	                deliveryStatistic.setLastGenerated(mailingBackendLog.getCurrentMails());
	                deliveryStatistic.setLastTotal(mailingBackendLog.getTotalMails());
	                deliveryStatistic.setLastDate(mailingBackendLog.getTimestamp());
	                deliveryStatistic.setGenerateStartTime(mailingBackendLog.getCreationDate());
	            } else {
	                deliveryStatistic.setLastDate(new Date());
	            }
	            lastBackend = true;
	        } catch (Exception e) {
	            lastBackend = false;
	        }

	        // no entry in mailing_backend_log_tbl ==> don't proceed:
	        if (!"NO".equals(deliveryStatistic.getLastType()) && !lastBackend) {
	            return deliveryStatistic;
	        }

	        String statusField = getStatusField(mailingType);

	        // check generation status first
			MaildropEntry maildropGenerationStatus = deliveryStatDao.getFirstMaildropGenerationStatus(companyID, mailingID, statusField);
			if (maildropGenerationStatus != null) {
				deliveryStatistic.setOptimizeMailGeneration(maildropGenerationStatus.getMailGenerationOptimization());
				deliveryStatistic.setScheduledGenerateTime(maildropGenerationStatus.getGenDate());
				deliveryStatistic.setScheduledSendTime(maildropGenerationStatus.getSendDate());
				final MaildropGenerationStatus aktMdropStatusOrNull = MaildropGenerationStatus.fromCodeOrNull(maildropGenerationStatus.getGenStatus());

				if(aktMdropStatusOrNull != null) {
					switch(aktMdropStatusOrNull) {
					case SCHEDULED:
						deliveryStatistic.setStatus(DeliveryStatus.SCHEDULED);
						break;
					case NOW:
						deliveryStatistic.setStatus(DeliveryStatus.SCHEDULED);
						break;
					case WORKING:
						deliveryStatistic.setStatus(DeliveryStatus.GENERATING);
						break;
					case FINISHED:
						deliveryStatistic.setStatus(DeliveryStatus.GENERATED);
						break;
					default:
						return deliveryStatistic;
					}
				} else {
					return deliveryStatistic;
				}
			} else {
				// mailing not scheduled for sending:
				deliveryStatistic.setStatus(DeliveryStatus.NOT_SENT);
			}

	        //----------------------------------------------------------------------
	        if (!deliveryStatistic.getLastType().equalsIgnoreCase(MaildropStatus.WORLD.getCodeString())) {
	            int lastWorldMailingStatusID = mailingDao.getStatusidForWorldMailing(mailingID, companyID);
	            MailingBackendLog lastWorldMailingBackendLog = lastWorldMailingStatusID != 0
	                    ? deliveryStatDao.getLastMailingBackendLog(lastWorldMailingStatusID)
	                    : null;

	            if (lastWorldMailingBackendLog != null) {
	                // world mailing has been generated, but a test or admin mailing follows
	                deliveryStatistic.setTotalMails(lastWorldMailingBackendLog.getTotalMails());
	                deliveryStatistic.setGeneratedMails(lastWorldMailingBackendLog.getCurrentMails());
	                deliveryStatistic.setGenerateEndTime(lastWorldMailingBackendLog.getTimestamp());
	                deliveryStatistic.setGenerateStartTime(lastWorldMailingBackendLog.getCreationDate());

	                deliveryStatistic.setSentMails(getSentMails(lastWorldMailingStatusID));
	                deliveryStatistic.setSendStartTime(deliveryStatDao.getSendStartTime(lastWorldMailingStatusID));
	                deliveryStatistic.setSendEndTime(deliveryStatDao.getSendEndTime(lastWorldMailingStatusID));

	                deliveryStatistic.setStatus(resolveWorldMailingStatus(deliveryStatistic));
	            }
	        } else {
	            // detailed stats for mailings being generated:
	            try {
	                MailingBackendLog mailingBackendLog = deliveryStatDao.getLastWorldMailingBackendLog(mailingID);
	                if (mailingBackendLog != null) {
	                    deliveryStatistic.setTotalMails(mailingBackendLog.getTotalMails());
	                    deliveryStatistic.setGeneratedMails(mailingBackendLog.getCurrentMails());
	                    deliveryStatistic.setGenerateEndTime(mailingBackendLog.getTimestamp());
	                    deliveryStatistic.setGenerateStartTime(mailingBackendLog.getCreationDate());

	                    // loadSendDate
	                    try {
	                        deliveryStatistic.setScheduledSendTime(deliveryStatDao.getSendDateByStatusId(statusID));
	                    } catch (Exception e) {
	                        return deliveryStatistic;
	                    }

	                    deliveryStatistic.setSentMails(getSentMails(statusID));
	                    deliveryStatistic.setSendStartTime(deliveryStatDao.getSendStartTime(statusID));
	                    deliveryStatistic.setSendEndTime(deliveryStatDao.getSendEndTime(statusID));

	                    deliveryStatistic.setStatus(resolveWorldMailingStatus(deliveryStatistic));
	                }
	            } catch (Exception e) {
	                logger.error("Error in getDeliveryStatsForMailingType({}, {}, {}): {}", companyID, mailingID, mailingType, e.getMessage(), e);
	                return deliveryStatistic;
	            }
	        }

	        updateCancelStateIfMailingStopped(deliveryStatistic, mailingID);

	        return deliveryStatistic;
        }
    }

    private static DeliveryStatus resolveWorldMailingStatus(DeliveryStat deliveryStatistic) {
        int totalMails = deliveryStatistic.getTotalMails();

        if (deliveryStatistic.getGeneratedMails() != totalMails) {
            return DeliveryStatus.GENERATING;
        }
        if (deliveryStatistic.getSentMails() == totalMails) {
            return DeliveryStatus.SENT;
        }
        Date scheduledSendTime = deliveryStatistic.getScheduledSendTime();
        if (scheduledSendTime != null && scheduledSendTime.after(new Date())) {
            return DeliveryStatus.GENERATED;
        }
        return DeliveryStatus.SENDING;
    }

    private void updateCancelStateIfMailingStopped(DeliveryStat deliveryStatistic, int mailingID) {
        if (!mailingStopService.isStopped(mailingID)) {
            return;
        }

        DeliveryStatus status = deliveryStatistic.getStatus();
        deliveryStatistic.setStatus(switch (status) {
            case GENERATING -> DeliveryStatus.PAUSED_GENERATION;
            case GENERATED, SENDING -> DeliveryStatus.PAUSED_DELIVERY;
            case NOT_SENT -> DeliveryStatus.CANCELLED;
            default -> status;
        });
    }
    
    private String getStatusField(MailingType mailingType) {
        if (mailingType != null) {
            switch (mailingType) {
                case NORMAL:
                    return MaildropStatus.WORLD.getCodeString();
        
                case DATE_BASED:
                    return MaildropStatus.DATE_BASED.getCodeString();
        
                case ACTION_BASED:
                    //TODO: check if it's possible to change UNKNOWN_C to ACTION_BASED('E')
                    return MaildropStatus.UNKNOWN_C.getCodeString();
        
                default:
                    //nothing do
            }
        }
        return MaildropStatus.WORLD.getCodeString();
    }
}
