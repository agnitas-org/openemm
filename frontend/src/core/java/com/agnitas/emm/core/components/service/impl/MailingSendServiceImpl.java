/*

    Copyright (C) 2006-2026 AGNITAS AG (https://www.agnitas.org)

    This program is free software: you can redistribute it and/or modify it under the terms of the GNU Affero General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
    This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.
    You should have received a copy of the GNU Affero General Public License along with this program. If not, see <https://www.gnu.org/licenses/#AGPL>.

*/

package com.agnitas.emm.core.components.service.impl;

import static com.agnitas.util.Const.Mvc.ERROR_MSG;
import static org.apache.commons.lang3.ArrayUtils.isNotEmpty;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.EnumSet;
import java.util.GregorianCalendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.agnitas.beans.Admin;
import com.agnitas.beans.BindingEntry;
import com.agnitas.beans.BindingEntry.UserType;
import com.agnitas.beans.Company;
import com.agnitas.beans.MaildropEntry;
import com.agnitas.beans.Mailing;
import com.agnitas.beans.MailingComponent;
import com.agnitas.beans.MailingSendOptions;
import com.agnitas.beans.Mailinglist;
import com.agnitas.beans.MediatypeEmail;
import com.agnitas.beans.Target;
import com.agnitas.beans.impl.BindingEntryImpl;
import com.agnitas.beans.impl.MaildropEntryImpl;
import com.agnitas.beans.impl.TargetImpl;
import com.agnitas.dao.BindingEntryDao;
import com.agnitas.dao.CompanyDao;
import com.agnitas.dao.MailingDao;
import com.agnitas.dao.OnepixelDao;
import com.agnitas.dao.RecipientDao;
import com.agnitas.dao.TrackableLinkDao;
import com.agnitas.emm.common.MailingStatus;
import com.agnitas.emm.common.MailingType;
import com.agnitas.emm.common.UserStatus;
import com.agnitas.emm.core.JavaMailService;
import com.agnitas.emm.core.Permission;
import com.agnitas.emm.core.birtreport.dto.BirtReportType;
import com.agnitas.emm.core.blacklist.service.BlacklistService;
import com.agnitas.emm.core.bounce.service.BounceFilterService;
import com.agnitas.emm.core.commons.util.ConfigService;
import com.agnitas.emm.core.commons.util.ConfigValue;
import com.agnitas.emm.core.components.entity.MailGenerationOptimizationMode;
import com.agnitas.emm.core.components.entity.TestRunOption;
import com.agnitas.emm.core.components.exception.InvalidMethodForMailingtypeException;
import com.agnitas.emm.core.components.form.MailingTestSendForm;
import com.agnitas.emm.core.components.logger.MailingSendLogWriter;
import com.agnitas.emm.core.components.service.MailingBlockSizeService;
import com.agnitas.emm.core.components.service.MailingReportScheduleService;
import com.agnitas.emm.core.components.service.MailingSendService;
import com.agnitas.emm.core.components.service.MailingTriggerService;
import com.agnitas.emm.core.maildrop.MaildropGenerationStatus;
import com.agnitas.emm.core.maildrop.MaildropStatus;
import com.agnitas.emm.core.maildrop.service.MaildropService;
import com.agnitas.emm.core.mailing.enums.BlocksizeSteppingOption;
import com.agnitas.emm.core.mailing.forms.MailingIntervalSettingsForm;
import com.agnitas.emm.core.mailing.service.MailingBaseService;
import com.agnitas.emm.core.mailing.service.MailingDeliveryBlockingService;
import com.agnitas.emm.core.mailing.service.MailingModel;
import com.agnitas.emm.core.mailing.service.MailingService;
import com.agnitas.emm.core.mailing.service.MailingStopService;
import com.agnitas.emm.core.mailing.service.MailingStopServiceException;
import com.agnitas.emm.core.mailinglist.dao.MailinglistDao;
import com.agnitas.emm.core.mediatypes.common.MediaTypes;
import com.agnitas.emm.core.mediatypes.service.MediaTypesService;
import com.agnitas.emm.core.target.exception.TargetGroupPersistenceException;
import com.agnitas.emm.core.target.service.TargetCopyService;
import com.agnitas.emm.core.target.service.TargetService;
import com.agnitas.emm.core.useractivitylog.bean.UserAction;
import com.agnitas.emm.core.validator.ValidationException;
import com.agnitas.exception.BadRequestException;
import com.agnitas.messages.I18nString;
import com.agnitas.messages.Message;
import com.agnitas.service.ServiceResult;
import com.agnitas.service.SimpleServiceResult;
import com.agnitas.util.AgnUtils;
import com.agnitas.util.DateUtilities;
import com.agnitas.util.StringUtil;
import com.agnitas.util.Tuple;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.time.DateUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service("mailingSendService")
public class MailingSendServiceImpl implements MailingSendService {

    private static final Logger logger = LogManager.getLogger(MailingSendServiceImpl.class);
    private static final Message ALREADY_ACTIVE_MSG = Message.exact("Already active.");

    private static final List<Integer> SPEED_OPTIONS = Stream.of(BlocksizeSteppingOption.values())
            .map(BlocksizeSteppingOption::getMailsPerHour)
            .toList();

    protected final MailingSendLogWriter logWriter;
    protected final MailingDao mailingDao;
    protected final MailingService mailingService;
    protected final MaildropService maildropService;
    protected final ConfigService configService;
    protected final TargetService targetService;
    private final MailingTriggerService mailingTriggerService;
    private final MailingBlockSizeService blockSizeService;
    private final MailinglistDao mailinglistDao;
    private final OnepixelDao onepixelDao;
    private final TrackableLinkDao trackableLinkDao;
    private final RecipientDao recipientDao;
    private final CompanyDao companyDao;
    private final MailingBaseService mailingBaseService;
    private final BlacklistService blacklistService;
    private final MailingReportScheduleService mailingReportScheduleService;
    protected final MailingDeliveryBlockingService mailingDeliveryBlockingService;
    private final BounceFilterService bounceFilterService;
    private final JavaMailService javaMailService;
    private final MailingStopService mailingStopService;
    private final MediaTypesService mediaTypesService;
    private final BindingEntryDao bindingEntryDao;
    private final TargetCopyService targetCopyService;

    @Autowired
    public MailingSendServiceImpl(
            MailingSendLogWriter logWriter,
            MailingDao mailingDao,
            MailingTriggerService mailingTriggerService,
            MailingBlockSizeService blockSizeService,
            ConfigService configService,
            MailinglistDao mailinglistDao,
            MailingService mailingService,
            MaildropService maildropService,
            OnepixelDao onepixelDao,
            TrackableLinkDao trackableLinkDao,
            RecipientDao recipientDao,
            CompanyDao companyDao,
            MailingBaseService mailingBaseService,
            BlacklistService blacklistService,
            MailingReportScheduleService mailingReportScheduleService,
            MailingDeliveryBlockingService mailingDeliveryBlockingService,
            BounceFilterService bounceFilterService,
            JavaMailService javaMailService,
            MailingStopService mailingStopService,
            MediaTypesService mediaTypesService,
            BindingEntryDao bindingEntryDao,
            TargetService targetService,
            TargetCopyService targetCopyService
    ) {
        this.logWriter = logWriter;
        this.mailingDao = mailingDao;
        this.mailingTriggerService = mailingTriggerService;
        this.blockSizeService = blockSizeService;
        this.configService = configService;
        this.mailinglistDao = mailinglistDao;
        this.mailingService = mailingService;
        this.maildropService = maildropService;
        this.onepixelDao = onepixelDao;
        this.trackableLinkDao = trackableLinkDao;
        this.recipientDao = recipientDao;
        this.companyDao = companyDao;
        this.mailingBaseService = mailingBaseService;
        this.blacklistService = blacklistService;
        this.mailingReportScheduleService = mailingReportScheduleService;
        this.mailingDeliveryBlockingService = mailingDeliveryBlockingService;
        this.bounceFilterService = bounceFilterService;
        this.javaMailService = javaMailService;
        this.mailingStopService = mailingStopService;
        this.mediaTypesService = mediaTypesService;
        this.bindingEntryDao = bindingEntryDao;
        this.targetService = targetService;
        this.targetCopyService = targetCopyService;
    }

    @Override
    public List<Integer> getAvailableSendingSpeedOptions(int companyID) {
        if (!configService.getBooleanValue(ConfigValue.ForceSteppingBlocksize, companyID)) {
            return SPEED_OPTIONS;
        }

        int maxSendingSpeed = configService.getIntegerValue(ConfigValue.DefaultBlocksizeValue, companyID);
        return SPEED_OPTIONS.stream()
                .filter(v -> v <= maxSendingSpeed && v != BlocksizeSteppingOption.UNLIMITED.getMailsPerHour())
                .toList();
    }

    @Override
    public ServiceResult<UserAction> sendMailing(Mailing mailing, MailingSendOptions options, Admin admin) {
        int companyId = mailing.getCompanyID();
        if (isLimitationForSendExists(companyId)) {
            return ServiceResult.error(Message.of("error.company.mailings.sent.forbidden"));
        }

        if (DeliveryType.TEST.equals(options.getDeliveryType())) {
            return trySendTestMailing(mailing, Collections.emptyList(), options);
        }

        if (DeliveryType.ADMIN.equals(options.getDeliveryType())) {
            return sendAdminMailing(mailing, options);
        }

        if (MailingType.NORMAL.equals(mailing.getMailingType()) || MailingType.FOLLOW_UP.equals(mailing.getMailingType())) {
            return sendWorldMailing(mailing, options, admin);
        }

        if (MailingType.DATE_BASED.equals(mailing.getMailingType())) {
            return activateDateBasedMailing(mailing, options, admin);
        }

        if (MailingType.ACTION_BASED.equals(mailing.getMailingType())) {
            return activateActionBasedMailing(mailing, options);
        }

        return ServiceResult.error();
    }

    @Override
    public ServiceResult<UserAction> sendWorldMailing(Mailing mailing, MailingSendOptions sendOptions, Admin admin) {
        int companyID = mailing.getCompanyID();
        int mailingID = mailing.getId();
        MailingType mailingType = mailing.getMailingType();

        if (mailingType != MailingType.FOLLOW_UP && maildropService.isActiveMailing(mailingID, companyID)) {
            return ServiceResult.error(ALREADY_ACTIVE_MSG);
        }

        if (mailingService.isPostMailing(mailing)) {
            return ServiceResult.error(Message.exact("Can't send Post mailing with this method"));
        }

        int numberOfRecipients = mailinglistDao.getNumberOfActiveWorldSubscribers(mailing.getTargetID(), companyID, mailing.getMailinglistID());

        SimpleServiceResult result = isRequiredDataAndComponentsExists(mailing, numberOfRecipients);

        if (!result.isSuccess()) {
            return ServiceResult.error(result.getErrorMessages());
        }

        activateDeeptrackingIfPossible(mailingID, companyID);
        scheduleReport(admin, mailing, sendOptions);

        updateMediatypeEmail(mailing, sendOptions);

        int generationStatus = MaildropGenerationStatus.NOW.getCode();
        Date generationDate = detectGenerationDate(companyID, sendOptions.getDate(), sendOptions.isFromWorkflow());

        if (isDateForImmediateDelivery(generationDate)) {
            if (mailingType == MailingType.NORMAL && isPrioritized(mailing)) {
                generationStatus = MaildropGenerationStatus.SCHEDULED.getCode();
            }
        } else {
            generationStatus = MaildropGenerationStatus.SCHEDULED.getCode();
            mailing.setSenddate(sendOptions.getDate());
            mailingDao.updateStatus(mailing.getCompanyID(), mailing.getId(), MailingStatus.SCHEDULED, mailing.getSenddate());
        }

        MaildropEntry maildrop = prepareMaildropForWorldDelivery(mailing, sendOptions, generationDate, generationStatus);

        if (sendOptions.isFromWorkflow()) {
            maildropService.cleanup(mailing.getMaildropStatus());
        }

        int maildropId = maildropService.saveMaildropEntry(maildrop);
        mailingDeliveryBlockingService.blockByAutoImport(mailingID, sendOptions.getRequiredAutoImport(), maildropId);

        if (generationStatus == MaildropGenerationStatus.NOW.getCode()) {
            mailingTriggerService.triggerMailing(maildropId, mailingType);
            mailingDao.updateStatus(mailing.getCompanyID(), mailing.getId(), MailingStatus.SCHEDULED, mailing.getSenddate());
        }

        if (sendOptions.isCleanupTestsBeforeDelivery()) {
            clearTestActionsData(mailingID, companyID);
        }

        logger.info("send mailing id: {} type: {}", mailingID, MaildropStatus.WORLD.getCode());

        UserAction action;
        if (mailingType == MailingType.INTERVAL) {
            action = createIntervalMailingActivationAction(mailing, maildrop.getSendDate(), "send to world recipients");
        } else {
            action = createScheduleMailingAction(mailing, maildrop.getSendDate(), "send to world recipients");
        }

        return new ServiceResult<>(action, true, result.getSuccessMessages(), result.getWarningMessages(), result.getErrorMessages());
    }

    protected ServiceResult<UserAction> trySendTestMailing(Mailing mailing, List<String> testRecipients, MailingSendOptions sendOptions) {
        int numberOfRecipients;
        if (!testRecipients.isEmpty()) {
            numberOfRecipients = testRecipients.size();
        } else {
            numberOfRecipients = mailinglistDao.getNumberOfActiveTestSubscribers(mailing.getTargetID(), mailing.getCompanyID(), mailing.getMailinglistID());
        }

        SimpleServiceResult result = isRequiredDataAndComponentsExists(mailing, numberOfRecipients, false, true);
        UserAction action = null;
        if (result.isSuccess()) {
            int maxAdminMails = configService.getIntegerValue(ConfigValue.MaxAdminMails, mailing.getCompanyID());

            if (isRecipientsCountLimitExceeds(numberOfRecipients, maxAdminMails)) {
                return ServiceResult.error(Message.of("error.mailing.send.admin.maxMails", maxAdminMails));
            }

            sendTest(mailing, testRecipients, MaildropStatus.TEST, sendOptions);
            action = createUserActionForTestMailingSent(mailing, new Date(), false);
        }

        return new ServiceResult<>(action, result.isSuccess(), result.getSuccessMessages(), result.getWarningMessages(), result.getErrorMessages());
    }

    private void sendTest(Mailing mailing, List<String> testRecipients, MaildropStatus maildropStatus, MailingSendOptions sendOptions) {
        updateMediatypeEmail(mailing, sendOptions);

        int companyId = mailing.getCompanyID();
        int mailingId = mailing.getId();
        MailingType type = mailing.getMailingType();

        MaildropEntry maildrop = prepareMaildropForTestDelivery(mailing, maildropStatus, sendOptions);

        if (sendOptions.isFromWorkflow()) {
            // Remove an existing maildrop entries
            maildropService.cleanup(mailing.getMaildropStatus());
        }

        int maildropId = maildropService.saveMaildropEntry(maildrop);

        List<Integer> savedTestRecipients = saveTestRecipients(testRecipients, mailing);
        maildropService.selectTestRecipients(companyId, maildropId, savedTestRecipients);

        if (!(sendOptions.isFromWorkflow() && MailingType.DATE_BASED.equals(type))) {
            mailingTriggerService.triggerMailing(maildropId, type);
            updateStatusByMaildropStatus(mailing, maildropStatus);
        }

        if (sendOptions.isCleanupTestsBeforeDelivery()) {
            clearTestActionsData(mailingId, companyId);
        }

        logger.info("send mailing id: {} type: {}", mailingId, maildropStatus.getCode());
    }

    private UserAction createUserActionForTestMailingSent(Mailing mailing, Date sendDate, boolean adminSending) {
        MailingType mailingType = mailing.getMailingType();

        if (mailingType == MailingType.ACTION_BASED) {
            return createActionBasedActivationAction(mailing);
        }

        if (mailingType == MailingType.DATE_BASED) {
            return createDateBasedActivationAction(mailing, sendDate);
        }

        if (mailingType == MailingType.NORMAL || mailingType == MailingType.FOLLOW_UP) {
            return createScheduleMailingAction(
                    mailing,
                    sendDate,
                    adminSending ? "send to admin recipients" : "send to test recipients"
            );
        }

        return null;
    }

    private boolean isRecipientsCountLimitExceeds(int activeRecipientsCount, int limit) {
        return activeRecipientsCount > limit;
    }

    private UserAction createActionBasedActivationAction(Mailing mailing) {
        return new UserAction("do activate mailing", String.format("Mailing type: %s. %s", mailing.getMailingType().name(), getTriggerMailingDescription(mailing)));
    }

    private UserAction createDateBasedActivationAction(Mailing mailing, Date sendDate) {
        return new UserAction("do activate mailing", String.format("Mailing type: %s, at: %s. %s",
                mailing.getMailingType().name(),
                DateUtilities.getDateFormat(DateFormat.SHORT, Locale.UK).format(sendDate),
                getTriggerMailingDescription(mailing)));
    }

    private UserAction createScheduleMailingAction(Mailing mailing, Date sendDate, String actionDescription) {
        return new UserAction("do schedule mailing", String.format("Mailing type: %s, at: %s. %s",
                mailing.getMailingType().name(),
                DateUtilities.getDateTimeFormat(DateFormat.MEDIUM, DateFormat.SHORT, Locale.UK).format(sendDate),
                getRegularMailingDescription(mailing, actionDescription)));
    }

    protected UserAction createIntervalMailingActivationAction(Mailing mailing, Date sendDate, String actionDescription) {
        return new UserAction("do activate mailing", String.format("Mailing type: %s, next start at: %s. %s",
                mailing.getMailingType().name(),
                DateUtilities.getDateTimeFormat(DateFormat.MEDIUM, DateFormat.SHORT, Locale.UK).format(sendDate),
                getRegularMailingDescription(mailing, actionDescription)));
    }

    private String getRegularMailingDescription(Mailing mailing, String sendActionDescription) {
        return String.format(
                "%s (%d) (delivery type: %s)",
                mailing.getShortname(),
                mailing.getId(),
                sendActionDescription
        );
    }

    private String getTriggerMailingDescription(Mailing mailing) {
        return String.format("%s (%d)", mailing.getShortname(), mailing.getId());
    }

    @Override
    public SimpleServiceResult isRequiredDataAndComponentsExists(Mailing mailing) {
        return isRequiredDataAndComponentsExists(mailing, 0, true);
    }

    private SimpleServiceResult isRequiredDataAndComponentsExists(Mailing mailing, int numberOfRecipients) {
        return isRequiredDataAndComponentsExists(mailing, numberOfRecipients, false);
    }

    private SimpleServiceResult isRequiredDataAndComponentsExists(
            Mailing mailing,
            int numberOfRecipients,
            boolean ignoreRecipientsCountCheck
    ) {
        return isRequiredDataAndComponentsExists(mailing, numberOfRecipients, ignoreRecipientsCountCheck, false);
    }

    private SimpleServiceResult isRequiredDataAndComponentsExists(
            Mailing mailing,
            int numberOfRecipients,
            boolean ignoreRecipientsCountCheck,
            boolean isTestSend
    ) {
        if (!isMailinglistExists(mailing.getMailinglistID(), mailing.getCompanyID())) {
            return SimpleServiceResult.simpleError(Message.of("noMailinglistAssigned"));
        }

        if (!ignoreRecipientsCountCheck
                && numberOfRecipients == 0
                && (mailing.getMailingType() == MailingType.NORMAL || isTestSend)) {
            return SimpleServiceResult.simpleError(Message.of("error.mailing.no_subscribers"));
        }

        List<Message> warnings = new ArrayList<>();

        if (mailingDao.hasEmail(mailing.getCompanyID(), mailing.getId())) {
            MediatypeEmail param = mailing.getEmailParam();

            if (!isTextVersionExists(mailing)) {
                if (mailingService.isTextVersionRequired(mailing.getCompanyID(), mailing.getId())) {
                    return SimpleServiceResult.simpleError(Message.of("error.mailing.no_text_version"));
                } else {
                    warnings.add(Message.of("error.mailing.no_text_version"));
                }
            }

            if (!isHtmlVersionExists(mailing)) {
                return SimpleServiceResult.simpleError(Message.of("error.mailing.no_html_version"));
            }

            if (StringUtils.isBlank(param.getSubject())) {
                return SimpleServiceResult.simpleError(Message.of("error.mailing.subject.too_short"));
            }

            if (!isSenderAddressExists(param)) {
                return SimpleServiceResult.simpleError(Message.of("error.mailing.sender_adress"));
            }
        }

        return SimpleServiceResult.simpleWarning(warnings);
    }

    private boolean isMailinglistExists(int mailinglistId, int companyId) {
        Mailinglist mailinglist = mailinglistDao.getMailinglist(mailinglistId, companyId);
        return mailinglist != null;
    }

    private boolean isTextVersionExists(Mailing mailing) {
        return !isContentBlank(mailing, mailing.getTextTemplate());
    }

    private boolean isHtmlVersionExists(Mailing mailing) {
        // Check the HTML version unless mail format is "only text".
        return mailing.getEmailParam().getMailFormat() == MailingModel.Format.TEXT.getCode()
                || !isContentBlank(mailing, mailing.getHtmlTemplate());
    }

    private boolean isSenderAddressExists(MediatypeEmail param) {
        return !StringUtils.isBlank(param.getFromAdr());
    }

    @Override
    public ServiceResult<UserAction> sendTestMailing(Mailing mailing, MailingTestSendForm form, Admin admin) {
        TestRunOption testRunOption = form.getTestRunOption();
        MailingSendOptions.Builder sendOptionsBuilder = MailingSendOptions.builder()
                .setAdminTargetGroupId(form.getAdminTargetGroupID());

        if (form.isRequestApproval()) {
            sendOptionsBuilder.setApprovalRequester(admin.getAdminID());

            String[] approvalEmails = mailinglistDao.getApprovalEmails(mailing.getMailinglistID());
            if (ArrayUtils.isNotEmpty(approvalEmails)) {
                form.setTestRunOption(TestRunOption.RECIPIENT);
                form.setMailingTestRecipients(approvalEmails);
            }
        }

        if (testRunOption == TestRunOption.RECIPIENT) {
            checkTestRecipients(admin.getCompanyID(), getTestSingleRecipients(form));
        } else if (testRunOption == TestRunOption.SEND_TO_SELF && isNotEmpty(form.getMailingTestRecipients())) { // personalized test GWUA-5664
            int recipientOfAdmin = recipientDao.getOrCreateRecipientOfAdmin(admin);
            sendOptionsBuilder.setOverwriteTestRecipientId(recipientOfAdmin);
        } else if (testRunOption == TestRunOption.SEND_TO_SELF) {
            form.setMailingTestRecipients(new String[]{admin.getEmail()});
        }
        return trySendTestMailing(mailing, Arrays.asList(form.getMailingTestRecipients()), sendOptionsBuilder.build());
    }

    @Override
    public ServiceResult<UserAction> sendAdminMailing(Mailing mailing, MailingSendOptions sendOptions) {
        int numberOfRecipients = mailinglistDao.getNumberOfActiveAdminSubscribers(mailing.getTargetID(), mailing.getCompanyID(), mailing.getMailinglistID());

        SimpleServiceResult result = isRequiredDataAndComponentsExists(mailing, numberOfRecipients);
        UserAction userAction = null;

        if (result.isSuccess()) {
            int maxAdminMails = configService.getIntegerValue(ConfigValue.MaxAdminMails, mailing.getCompanyID());

            if (isRecipientsCountLimitExceeds(numberOfRecipients, maxAdminMails)) {
                return ServiceResult.error(Message.of("error.mailing.send.admin.maxMails", maxAdminMails));
            }

            sendTest(mailing, Collections.emptyList(), MaildropStatus.ADMIN, sendOptions);
            userAction = createUserActionForTestMailingSent(mailing, new Date(), true);
        }

        return new ServiceResult<>(userAction, result.isSuccess(), result.getSuccessMessages(), result.getWarningMessages(), result.getErrorMessages());
    }

    private void checkTestRecipients(int companyId, List<String> addresses) {
        if (addresses.isEmpty()) {
            throw new BadRequestException("enterEmailAddresses");
        }

        Set<Message> errors = new HashSet<>();
        boolean invalidEmailExists = false;

        for (String address : addresses) {
            if (AgnUtils.isEmailValid(address)) {
                if (blacklistService.blacklistCheckCompanyOnly(address, companyId)) {
                    errors.add(Message.of("error.email.blacklisted", address));
                }
            } else if (!invalidEmailExists) {
                invalidEmailExists = true;
                errors.add(Message.of("error.invalid.email"));
            }
        }

        if (!errors.isEmpty()) {
            throw new BadRequestException(errors);
        }
    }

    @Override
    public boolean isLimitationForSendExists(int companyId) {
        return companyId == 1 && !configService.getBooleanValue(ConfigValue.System_License_AllowMailingSendForMasterCompany);
    }

    protected MaildropEntry prepareMaildropForTestDelivery(Mailing mailing, MaildropStatus maildropStatus, MailingSendOptions options) {
        int companyId = mailing.getCompanyID();
        MailingType type = mailing.getMailingType();

        Date now = new Date();
        MaildropEntry maildrop = new MaildropEntryImpl();

        maildrop.setGenDate(now);
        maildrop.setGenChangeDate(now);
        maildrop.setStatus(maildropStatus.getCode());
        maildrop.setSendDate(now);
        maildrop.setGenStatus(MaildropGenerationStatus.NOW.getCode());
        maildrop.setMailingID(mailing.getId());
        maildrop.setCompanyID(companyId);
        maildrop.setAdminTestTargetID(Math.max(0, options.getAdminTargetGroupId()));
        maildrop.setOverwriteTestRecipient(options.getOverwriteTestRecipientId());

        if (options.isFromWorkflow() && MailingType.DATE_BASED.equals(type)) {
            // Set genstatus equals 0 to trigger WM-specific test sending mode of backend for date-based mailings.
            maildrop.setGenStatus(MaildropGenerationStatus.SCHEDULED.getCode());
        }

        if (type == MailingType.NORMAL || type == MailingType.FOLLOW_UP) {
            Tuple<Integer, Integer> result = blockSizeService.calculateBlocksizeStepping(companyId, 0, 0);

            maildrop.setStepping(result.getSecond());
            maildrop.setBlocksize(result.getFirst());
        }

        return maildrop;
    }

    private MaildropEntry prepareMaildropForWorldDelivery(Mailing mailing, MailingSendOptions sendOptions, Date generationDate, int generationStatus) {
        int companyID = mailing.getCompanyID();
        int mailingID = mailing.getId();

        MaildropEntry maildrop = new MaildropEntryImpl();

        maildrop.setGenDate(generationDate);
        maildrop.setStatus(MaildropStatus.WORLD.getCode());
        maildrop.setSendDate(sendOptions.getDate());
        maildrop.setGenStatus(generationStatus);
        maildrop.setGenChangeDate(new Date());
        maildrop.setMailingID(mailingID);
        maildrop.setCompanyID(companyID);

        setDeliveryOptionsToMaildrop(maildrop, sendOptions, mailing);

        return maildrop;
    }

    private void setDeliveryOptionsToMaildrop(MaildropEntry maildrop, MailingSendOptions sendOptions, Mailing mailing) {
        MailingType mailingType = mailing.getMailingType();

        maildrop.setMailGenerationOptimization(getMaildropGenerationCode(sendOptions.getGenerationOptimization()));
        maildrop.setMaxRecipients(sendOptions.getMaxRecipients());

        if (sendOptions.getGenerationOptimization() == MailGenerationOptimizationMode.NONE.getCode()
                && (mailingType == MailingType.NORMAL || mailingType == MailingType.FOLLOW_UP || mailingType == MailingType.DATE_BASED)) {
            Tuple<Integer, Integer> result = blockSizeService.calculateBlocksizeStepping(mailing.getCompanyID(), sendOptions.getStepping(), sendOptions.getBlockSize());

            maildrop.setStepping(result.getSecond());
            maildrop.setBlocksize(result.getFirst());
        }
    }

    @Override
    public ServiceResult<UserAction> activateDateBasedMailing(Mailing mailing, MailingSendOptions sendOptions, Admin admin) {
        int companyID = mailing.getCompanyID();
        int mailingID = mailing.getId();

        if (maildropService.isActiveMailing(mailingID, companyID)) {
            return ServiceResult.error(ALREADY_ACTIVE_MSG);
        }

        int numberOfRecipients = mailinglistDao.getNumberOfActiveWorldSubscribers(mailing.getTargetID(), companyID, mailing.getMailinglistID());
        SimpleServiceResult result = isRequiredDataAndComponentsExists(mailing, numberOfRecipients);

        if (!result.isSuccess()) {
            return ServiceResult.error(result.getErrorMessages());
        }

        if (sendOptions.isActivateAgainToday()) {
            mailingService.allowDateBasedMailingResending(mailingID);
        }

        activateDeeptrackingIfPossible(mailingID, companyID);
        MaildropEntry maildrop = prepareDateBasedMaildrop(mailing, sendOptions);

        if (sendOptions.isFromWorkflow()) {
            maildropService.cleanup(mailing.getMaildropStatus());
        }

        updateMediatypeEmail(mailing, sendOptions);
        int maildropId = maildropService.saveMaildropEntry(maildrop);
        mailingDeliveryBlockingService.blockByAutoImport(mailingID, sendOptions.getRequiredAutoImport(), maildropId);

        if (sendOptions.isCleanupTestsBeforeDelivery()) {
            clearTestActionsData(mailingID, companyID);
        }

        if (!sendOptions.isFromWorkflow()) {
            mailingDao.updateStatus(companyID, mailingID, MailingStatus.ACTIVE, null);
        }

        logger.info("send mailing id: {} type: {}", mailingID, MaildropStatus.DATE_BASED.getCode());

        return new ServiceResult<>(
                createDateBasedActivationAction(mailing, maildrop.getSendDate()),
                true,
                result.getSuccessMessages(),
                result.getWarningMessages(),
                result.getErrorMessages()
        );
    }

    private MaildropEntry prepareDateBasedMaildrop(Mailing mailing, MailingSendOptions options) {
        Date sendDate = truncateDateSecondsAndMilliseconds(options.getDate());
        Date generationDate = detectGenerationDate(mailing.getCompanyID(), sendDate, options.isFromWorkflow());

        MaildropEntry maildrop = new MaildropEntryImpl();

        maildrop.setGenDate(generationDate);
        maildrop.setStatus(MaildropStatus.DATE_BASED.getCode());
        maildrop.setSendDate(sendDate);
        maildrop.setGenStatus(MaildropGenerationStatus.NOW.getCode());
        maildrop.setGenChangeDate(new Date());
        maildrop.setMailingID(mailing.getId());
        maildrop.setCompanyID(mailing.getCompanyID());

        setDeliveryOptionsToMaildrop(maildrop, options, mailing);

        return maildrop;
    }

    @Override
    public ServiceResult<UserAction> activateActionBasedMailing(Mailing mailing, MailingSendOptions sendOptions) {
        int companyID = mailing.getCompanyID();
        int mailingID = mailing.getId();

        if (maildropService.isActiveMailing(mailingID, companyID)) {
            return ServiceResult.error(ALREADY_ACTIVE_MSG);
        }

        SimpleServiceResult result = isRequiredDataAndComponentsExists(mailing);

        if (!result.isSuccess()) {
            return ServiceResult.error(result.getErrorMessages());
        }

        activateDeeptrackingIfPossible(mailingID, companyID);
        MaildropEntry maildrop = prepareActionBasedMaildrop(mailing);

        if (sendOptions.isFromWorkflow()) {
            updateMediatypeEmail(mailing, sendOptions);
            maildropService.cleanup(mailing.getMaildropStatus());
        }

        maildropService.saveMaildropEntry(maildrop);

        if (sendOptions.isCleanupTestsBeforeDelivery()) {
            clearTestActionsData(mailingID, companyID);
        }

        if (!sendOptions.isFromWorkflow()) {
            mailingDao.updateStatus(companyID, mailingID, MailingStatus.ACTIVE, null);
        }

        logger.info("send mailing id: {} type: {}", mailingID, MaildropStatus.ACTION_BASED.getCode());

        return new ServiceResult<>(createActionBasedActivationAction(mailing), true, result.getSuccessMessages(), result.getWarningMessages(), result.getErrorMessages());
    }

    private MaildropEntry prepareActionBasedMaildrop(Mailing mailing) {
        Date now = new Date();
        MaildropEntry maildrop = new MaildropEntryImpl();

        maildrop.setGenDate(now);
        maildrop.setStatus(MaildropStatus.ACTION_BASED.getCode());
        maildrop.setSendDate(now);
        maildrop.setGenStatus(MaildropGenerationStatus.NOW.getCode());
        maildrop.setGenChangeDate(now);
        maildrop.setMailingID(mailing.getId());
        maildrop.setCompanyID(mailing.getCompanyID());

        return maildrop;
    }

    private String getMaildropGenerationCode(int generationModeCode) {
        return MailGenerationOptimizationMode.findByCode(generationModeCode)
                .map(MailGenerationOptimizationMode::getMaildropCode)
                .orElse(null);
    }

    private void updateMediatypeEmail(Mailing mailing, MailingSendOptions sendOptions) {
        MediatypeEmail emailParam = mailing.getEmailParam();
        if (emailParam == null) {
            return;
        }

        emailParam.setDoublechecking(sendOptions.isCheckForDuplicateRecords());
        emailParam.setSkipempty(sendOptions.isSkipWithEmptyTextContent());
        emailParam.setCleanupTestsBeforeDelivery(sendOptions.isCleanupTestsBeforeDelivery());
        emailParam.setApprovalRequester(sendOptions.getApprovalRequester());

        if (sendOptions.getFollowupFor() > 0) {
            emailParam.setFollowupFor(String.valueOf(sendOptions.getFollowupFor()));
        }

        mediaTypesService.saveMediatypes(mailing.getCompanyID(), mailing.getId(), mailing.getMediatypes());
    }

    @Override
    public boolean updateDoubleCheckOnSending(int companyId, int mailingId, boolean enableDoubleCheck) {
        final Mailing mailing = mailingService.getMailing(companyId, mailingId);
        final MediatypeEmail emailParam = mailing.getEmailParam();

        if (emailParam == null) {
            logger.info("Unable to update double check settings for mailing {}. Email parameters not found.", mailingId);
            return false;
        }

        emailParam.setDoublechecking(enableDoubleCheck);
        mediaTypesService.saveMediatypes(mailing.getCompanyID(), mailing.getId(), mailing.getMediatypes());

        return true;
    }

    @Override
    public int saveTestRunTarget(int mailingId, String targetName, String[] emails, Admin admin) throws TargetGroupPersistenceException {
        int companyId = admin.getCompanyID();
        validateTestSendTargetName(targetName);
        validateTestSendTargetEmails(emails, admin);
        Target oldTarget = targetService.getTargetByName(targetName, companyId);
        if (oldTarget != null && !oldTarget.isAdminTestDelivery()) {
            throw new ValidationException("error.target.namealreadyexists");
        }
        Mailing mailing = mailingService.getMailing(mailingId, companyId, false);
        List<Integer> recipientIds = recipientDao.insertTestRecipients(mailing.getCompanyID(), List.of(emails));
        updateOrCreateTestBindings(recipientIds, mailing, companyId);

        Target newTarget = getTestRunTargetToSave(oldTarget, targetName, emails, admin);
        List<Message> errors = new ArrayList<>();
        int newId = targetService.saveTarget(admin, newTarget, oldTarget, errors, new ArrayList<>());
        if (CollectionUtils.isNotEmpty(errors)) {
            throw new ValidationException(errors);
        }
        return newId;
    }

    private void updateOrCreateTestBindings(List<Integer> recipientIds, Mailing mailing, int companyId) {
        recipientIds.forEach(recipientId -> Optional.ofNullable(bindingEntryDao
                .get(recipientId, companyId, mailing.getMailinglistID(), MediaTypes.EMAIL.getMediaCode()))
                .ifPresentOrElse(
                        binding -> updateExistingTestBinding(binding, companyId),
                        () -> insertNewTestBinding(recipientId, mailing)
                ));
    }

    private void updateExistingTestBinding(BindingEntry binding, int companyId) {
        int status = binding.getUserStatus();
        if (status == 0 || status == UserStatus.Suspend.getStatusCode()) {
            binding.setUserStatus(UserStatus.Active.getStatusCode());
            binding.setUserType(UserType.TestUser.getTypeCode());
            bindingEntryDao.updateBindings(companyId, binding);
        }
    }

    private void insertNewTestBinding(int recipientId, Mailing mailing) {
        BindingEntry binding = new BindingEntryImpl();
        binding.setCustomerID(recipientId);
        binding.setMailinglistID(mailing.getMailinglistID());
        binding.setUserType(UserType.TestUser.getTypeCode());
        binding.setUserStatus(UserStatus.Active.getStatusCode());
        binding.setUserRemark("Test recipient for delivery test");
        binding.setMediaType(MediaTypes.EMAIL.getMediaCode());
        bindingEntryDao.insertBindings(mailing.getCompanyID(), binding);
    }

    private void validateTestSendTargetEmails(String[] emails, Admin admin) {
        if (ArrayUtils.isEmpty(emails)) {
            throw new ValidationException("error.email.empty");
        }
        List<String> invalidEmails = Arrays.stream(emails)
                .filter(email -> !AgnUtils.isEmailValid(email))
                .toList();
        if (!invalidEmails.isEmpty()) {
            throw ValidationException.exact(
                    I18nString.t("error.email.invalid", admin.getLocale()) + ": " + String.join(", ", emails)
            );
        }
    }

    private void validateTestSendTargetName(String targetName) {
        if (StringUtils.length(targetName) < 3) {
            throw new ValidationException("error.name.too.short");
        }
        if (!targetService.checkIfTargetNameIsValid(targetName)) {
            throw new ValidationException("error.target.namenotallowed");
        }
    }

    private Target getTestRunTargetToSave(Target oldTarget, String targetName, String[] emails, Admin admin) {
        Target newTarget;
        if (oldTarget == null) {
            newTarget = new TargetImpl();
            newTarget.setCompanyID(admin.getCompanyID());
            newTarget.setAdminTestDelivery(true);
            newTarget.setTargetName(targetName);
        } else {
            newTarget = targetCopyService.copyTargetGroup(oldTarget, new TargetImpl());
        }
        newTarget.setEQL(generateTargetEqlFromRecipientEmails(emails));
        return newTarget;
    }

    private String generateTargetEqlFromRecipientEmails(String[] testRecipients) {
        return Arrays.stream(testRecipients)
                .map(email -> "`email` = '" + email + "'")
                .collect(Collectors.joining(" OR "));
    }

    @Override
    public void clearTestActionsData(int mailingID, int companyID) {
        // when the world mailing is sent we need to remove
        // - admin/test clicks
        // - admin/test openings
        // - admin/test data from success_xxx_tbl
        // as we don't want to show that in statistics
        onepixelDao.deleteAdminAndTestOpenings(mailingID, companyID);
        trackableLinkDao.deleteAdminAndTestClicks(mailingID, companyID);
        mailingDao.cleanTestDataInSuccessTbl(mailingID, companyID);
        mailingDao.cleanTestDataInMailtrackTbl(mailingID, companyID);
        bindingEntryDao.cleanAdminAndTestUnsubsriptions(companyID, mailingID);
    }

    @Override
    public void validateForTestRun(MailingTestSendForm form, int mailingId, int companyId) {
        TestRunOption testRunOption = form.getTestRunOption();
        if (form.isRequestApproval() && !List.of(TestRunOption.RECIPIENT, TestRunOption.TARGET).contains(testRunOption)) {
            throw new BadRequestException(ERROR_MSG);
        }
        if (mailingService.containsInvalidTargetGroups(companyId, mailingId)) {
            throw new BadRequestException("error.mailing.containsInvaidTargetGroups");
        }
    }

    private boolean isDateForImmediateDelivery(Date sendDate) {
        // Move "current time" into future, so we get a fairness period
        Date boundDate = DateUtilities.addMinutesToDate(new Date(), FAIRNESS_PERIOD_IN_MINUTES);
        return boundDate.after(sendDate);
    }

    private Date detectGenerationDate(int companyId, Date sendDate, boolean isFromWorkflow) {
        if (isFromWorkflow) {
            // since the decision icon creates a target group, like "mailing opened / not opened",
            // then the generation should start at the time of sending, because if it happens earlier,
            // then the recipients will not be found
            return sendDate;
        }

        if (isDateForImmediateDelivery(sendDate)) {
            return new Date();
        }

        Date generationDate = DateUtils.addMinutes(sendDate, -mailingService.getMailGenerationMinutes(companyId));

        if (DateUtilities.isPast(generationDate)) {
            return new Date();
        }

        return generationDate;
    }

    private Date truncateDateSecondsAndMilliseconds(Date date) {
        Calendar calendar = DateUtilities.calendar(date);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);

        return calendar.getTime();
    }

    protected List<Integer> saveTestRecipients(List<String> addresses, Mailing mailing) {
        if (CollectionUtils.isNotEmpty(addresses)) {
        	List<Integer> customerIds = recipientDao.insertTestRecipients(mailing.getCompanyID(), addresses);
            
    		for (int customerId : customerIds) {
    			if (!bindingEntryDao.exist(customerId, mailing.getCompanyID(), mailing.getMailinglistID(), MediaTypes.EMAIL.getMediaCode())) {
    				BindingEntry binding = new BindingEntryImpl();
    				binding.setBindingEntryDao(bindingEntryDao);

    				binding.setCustomerID(customerId);
    				binding.setMailinglistID(mailing.getMailinglistID());
    				binding.setUserType(UserType.TestUser.getTypeCode());
    				binding.setUserStatus(UserStatus.Suspend.getStatusCode());
    				binding.setUserRemark("Test recipient for delivery test");
    				binding.setMediaType(MediaTypes.EMAIL.getMediaCode());

    				bindingEntryDao.insertBindings(mailing.getCompanyID(), binding);
    			}
    		}
    		
    		return customerIds;
        }

        return Collections.emptyList();
    }

    private List<String> getTestSingleRecipients(MailingTestSendForm form) {
        String[] addresses = form.getMailingTestRecipients();

        if (addresses != null) {
            String[] notBlankAddresses = StringUtil.excludeBlank(addresses);
            addresses = Arrays.stream(notBlankAddresses)
                    .distinct()
                    .toArray(String[]::new);

            form.setMailingTestRecipients(addresses);

            return Arrays.asList(addresses);
        }

        return Collections.emptyList();
    }

    private void activateDeeptrackingIfPossible(int mailingID, int companyID) {
        if (companyDao.checkDeeptrackingAutoActivate(companyID)) {
            trackableLinkDao.activateDeeptracking(companyID, mailingID);
        }
    }

    private void scheduleReport(Admin admin, Mailing mailing, MailingSendOptions sendOptions) {
        if (sendOptions.isReportSendAfter24h()) {
            mailingReportScheduleService.scheduleNewReport(sendOptions.getReportEmails(), admin, mailing, sendOptions.getDate(), BirtReportType.TYPE_AFTER_MAILING_24HOURS);
        }

        if (sendOptions.isReportSendAfter48h()) {
            mailingReportScheduleService.scheduleNewReport(sendOptions.getReportEmails(), admin, mailing, sendOptions.getDate(), BirtReportType.TYPE_AFTER_MAILING_48HOURS);
        }

        if (sendOptions.isReportSendAfter1Week()) {
            mailingReportScheduleService.scheduleNewReport(sendOptions.getReportEmails(), admin, mailing, sendOptions.getDate(), BirtReportType.TYPE_AFTER_MAILING_WEEK);
        }
    }

    private boolean isContentBlank(Mailing mailing, MailingComponent template) {
        if (template == null) {
            return true;
        }

        return mailingBaseService.isContentBlank(template.getEmmBlock(), mailing.getDynTags());
    }

    protected boolean isPrioritized(Mailing mailing) {
        return false;
    }

    protected void updateStatusByMaildropStatus(Mailing mailing, MaildropStatus status) {
        if (status.getCode() == MaildropStatus.TEST.getCode()) {
            mailingDao.updateStatus(mailing.getCompanyID(), mailing.getId(), MailingStatus.TEST, null);
        } else if (status.getCode() == MaildropStatus.ADMIN.getCode()) {
            mailingDao.updateStatus(mailing.getCompanyID(), mailing.getId(), MailingStatus.ADMIN, null);
        }
    }

    @Override
    public boolean deactivateMailing(Mailing mailing, int companyId, boolean isWorkflowDriven) {
        if (mailing == null) {
            return false;
        }

        if (isWorkflowDriven && (mailing.getMailingType() == MailingType.ACTION_BASED || mailing.getMailingType() == MailingType.DATE_BASED)) {
            logger.warn("Tried to deactivate {} mailing (ID: {}) with driven workflow!", mailing.getMailingType().getWebserviceCode(), mailing.getId());
            return false;
        }

        if (mailing.getMailingType() == MailingType.ACTION_BASED && bounceFilterService.isMailingUsedInBounceFilterWithActiveAutoResponder(companyId, mailing.getId())) {
            return false;
        }

        maildropService.cleanup(mailing.getMaildropStatus());
        mailingDao.saveMailing(mailing, false);
        mailingDao.updateStatus(mailing.getCompanyID(), mailing.getId(), MailingStatus.DISABLE, null);

        return true;
    }

    @Override
    public void unlockMailing(Mailing mailing) {
        mailing.setLocked(0);
        MediatypeEmail emailParam = mailing.getEmailParam();
        if (emailParam != null) {
            emailParam.setApprovalRequester(0); // cancel approval request
        }
        mailingDao.saveMailing(mailing, false);
        mailingDao.updateStatus(mailing.getCompanyID(), mailing.getId(), MailingStatus.READY, null);
    }

    @Override
    public boolean deactivateIntervalMailing(Mailing mailing) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void deactivateIntervalMailing(int mailingId, Admin admin) {
        throw new UnsupportedOperationException();
    }

    @Override
    public SimpleServiceResult activateIntervalMailing(MailingIntervalSettingsForm intervalSettings, int requiredAutoImportId, Mailing mailing, Admin admin) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean canSendOrActivateMailing(Admin admin, Mailing mailing) {
        if (mailingService.isPostMailing(mailing)) {
            return false;
        }

        if (!maildropService.isActiveMailing(mailing.getId(), mailing.getCompanyID())) {
            if (admin.permissionAllowed(Permission.MAILING_CAN_SEND_ALWAYS)) {
                return true;
            }

            return !mailingService.isMailingLocked(mailing);
        }

        return false;
    }

    @Override
    public boolean isMailingActiveOrSent(Mailing mailing) {
        return maildropService.isActiveMailing(mailing.getId(), mailing.getCompanyID());
    }

    @Override
    public boolean cancelMailingDelivery(int mailingID, int companyId) {
        if (mailingService.isPostMailing(mailingID, companyId)) {
            return false;
        }

        try {
            return mailingStopService.stopMailing(companyId, mailingID, false);
        } catch (MailingStopServiceException e) {
            logger.error("Error stopping mailing {}", mailingID, e);
            return false;
        }
    }

    @Override
    public void sendEmail(Admin admin, String senderDomain) {
        int companyID = admin.getCompanyID();

        String toAddressList = configService.getValue(ConfigValue.Mailaddress_Support, companyID);
        Company company = companyDao.getCompany(companyID);
        String companyAdminMail = company.getContactTech();

        if (StringUtils.isNotBlank(companyAdminMail)) {
            toAddressList += ", " + companyAdminMail;
        }

        javaMailService.sendEmail(0, null, null, null, null, null, toAddressList, null,
                I18nString.getLocaleString("mandatoryDkimKeyMissing.subject", admin.getLocale()),
                I18nString.getLocaleString("mandatoryDkimKeyMissing.text", admin.getLocale(), String.format("%s (CID: %d)", company.getShortname(), companyID), senderDomain),
                I18nString.getLocaleString("mandatoryDkimKeyMissing.text", admin.getLocale(), String.format("%s (CID: %d)", company.getShortname(), companyID), senderDomain),
                "UTF-8");
    }

    @Override
    public void checkIfMailingCanBeSend(Mailing mailing, Date sendDate, TimeZone timeZone) {
        List<String> errors = new ArrayList<>();

        int fairnessPeriod = configService.getIntegerValue(ConfigValue.SendFairnessMinutes);

        Date currentDate = new GregorianCalendar(timeZone).getTime();
        currentDate = DateUtilities.addMinutesToDate(currentDate, -fairnessPeriod);

        boolean isDateValid = DateUtilities.millisecondsToMinutes(currentDate.getTime()) <= DateUtilities.millisecondsToMinutes(sendDate.getTime());
        if (isDateValid) {
            if (mailingService.isMissingNecessaryTargetGroup(mailing)) {
                errors.add("error.mailing.rulebased_without_target");
            }
        } else {
            errors.add("error.you_choose_a_time_before_the_current_time");
        }

        if (mailing.getMailingType() == MailingType.FOLLOW_UP
                && mailingService.isFollowupMailingDateBeforeDate(mailing, sendDate)) {
            errors.add("error.mailing.followup.senddate_before_basemail");
        }

        if (mailingService.containsInvalidTargetGroups(mailing.getCompanyID(), mailing.getId())) {
            errors.add("error.mailing.containsInvaidTargetGroups");
        }

        Mailinglist mailinglist = mailinglistDao.getMailinglist(mailing.getMailinglistID(), mailing.getCompanyID());
        if (mailinglist == null) {
            errors.add("noMailinglistAssigned");
        }

        if (!errors.isEmpty()) {
            throw new BadRequestException(errors.toArray(String[]::new));
        }
    }

    @Override
    public ServiceResult<UserAction> sendTest(int mailingId, Admin admin, MailingSendOptions.Builder builder) {
        builder.setDeliveryType(DeliveryType.TEST);
        Mailing mailing = mailingService.getMailing(admin.getCompanyID(), mailingId);
        return sendMailing(mailing, builder.build(), admin);
    }

    @Override
    public ServiceResult<UserAction> sendAdmin(int mailingId, Admin admin, MailingSendOptions.Builder builder) {
        builder.setDeliveryType(DeliveryType.ADMIN);
        Mailing mailing = mailingService.getMailing(admin.getCompanyID(), mailingId);
        return sendMailing(mailing, builder.build(), admin);
    }

    @Override
    public ServiceResult<UserAction> sendWorld(int mailingId, Admin admin, MailingSendOptions.Builder builder) {
        Mailing mailing = mailingService.getMailing(admin.getCompanyID(), mailingId);
        if (!EnumSet.of(MailingType.NORMAL, MailingType.FOLLOW_UP).contains(mailing.getMailingType())) {
            throw new InvalidMethodForMailingtypeException(mailing.getMailingType());
        }
        return sendMailing(mailing, builder.build(), admin);
    }

    @Override
    public ServiceResult<UserAction> activate(int mailingId, Admin admin, MailingSendOptions.Builder builder) {
        Mailing mailing = mailingService.getMailing(admin.getCompanyID(), mailingId);
        MailingType type = mailing.getMailingType();
        if (!EnumSet.of(MailingType.ACTION_BASED, MailingType.DATE_BASED, MailingType.INTERVAL).contains(type)) {
            throw new InvalidMethodForMailingtypeException(mailing.getMailingType());
        }
        return sendMailing(mailing, builder.build(), admin);
    }

    @Override
    public boolean deactivate(int mailingId, int companyId) {
        Mailing mailing = mailingService.getMailing(companyId, mailingId);
        if (!EnumSet
                .of(MailingType.DATE_BASED, MailingType.ACTION_BASED, MailingType.INTERVAL)
                .contains(mailing.getMailingType())) {
            throw new InvalidMethodForMailingtypeException(mailing.getMailingType());
        }
        if (!isMailingActiveOrSent(mailing)) {
            throw ValidationException.exact("Can't stop not active mailing");
        }
        return mailing.getMailingType() == MailingType.INTERVAL
                ? deactivateIntervalMailing(mailing)
                : deactivateMailing(mailing, companyId, false);
    }

    @Override
    public boolean cancel(int mailingId, int companyId) {
        Mailing mailing = mailingService.getMailing(companyId, mailingId);
        if (!EnumSet
                .of(MailingType.NORMAL, MailingType.FOLLOW_UP)
                .contains(mailing.getMailingType())) {
            throw new InvalidMethodForMailingtypeException(mailing.getMailingType());
        }
        if (!isMailingActiveOrSent(mailing)) {
            throw ValidationException.exact("Can't stop not active mailing");
        }
        return cancelMailingDelivery(mailingId, companyId);
    }
}
