package org.openas2;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.openas2.cert.CertificateFactory;
import org.openas2.lib.message.AS2Standards;
import org.openas2.message.MessageFactory;
import org.openas2.partner.PartnershipFactory;
import org.openas2.processor.ActiveModule;
import org.openas2.processor.Processor;
import org.openas2.processor.ProcessorModule;
import org.openas2.processor.receiver.DirectoryPollingModule;
import org.openas2.processor.sender.InterruptedSendReport;
import org.openas2.util.FileUtil;
import org.openas2.util.Logging;
import org.openas2.util.Properties;
import org.openas2.util.XMLUtil;
import org.w3c.dom.Node;

import jakarta.activation.CommandMap;
import jakarta.activation.MailcapCommandMap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;


public abstract class BaseSession implements Session {
    private Map<String, Component> components = new HashMap<String, Component>();
    private String baseDirectory;

    protected static final Logger LOGGER = LoggerFactory.getLogger(XMLSession.class);

    // Concurrent so the health check can look through it while the partnerships are being reloaded
    private Map<String, Map<String, Object>> polledDirectories = new ConcurrentHashMap<String, Map<String, Object>>();

    /**
     * Creates a <code>BaseSession</code> object, then calls the <code>init()</code> method.
     *
     * @throws OpenAS2Exception - - Houston we have a problem
     * @see #init()
     */
    public BaseSession() throws OpenAS2Exception {
        init();
    }

    @Override
    public void start() throws OpenAS2Exception {
        // Before anything starts, so every file found is one no running send can account for
        InterruptedSendReport.logInterruptedSends(this);
        getProcessor().startActiveModules();
        startPartnershipPollers();
    }

    @Override
    public void stop() throws Exception {
        // The "shutdown" command stops the session directly, so it has to wait here as well
        drainWorkInProgress();
        destroyPartnershipPollers(null);
        for (Component component : components.values()) {
            component.destroy();
        }
    }

    public CertificateFactory getCertificateFactory(String componentID) throws ComponentNotFoundException {
        return (CertificateFactory) getComponent(componentID);
    }

    public Map<String, Map<String, Object>> getPolledDirectories() {
        return polledDirectories;
    }

    public void setPolledDirectories(Map<String, Map<String, Object>> polledDirectories) {
        this.polledDirectories = polledDirectories;
    }

    /**
     * Registers a component to a specified ID.
     *
     * @param componentID registers the component to this ID
     * @param comp        component to register
     * @throws OpenAS2Exception 
     * @see Component
     */
    public void setComponent(String componentID, Component comp) throws OpenAS2Exception {
        Map<String, Component> objects = getComponents();
        if (objects.containsKey(componentID)) {
            throw new OpenAS2Exception("A component with this ID has already been regiostered: " + componentID);
        }
        objects.put(componentID, comp);
    }

    public Component getComponent(String componentID) throws ComponentNotFoundException {
        Map<String, Component> comps = getComponents();
        Component comp = comps.get(componentID);

        if (comp == null) {
            throw new ComponentNotFoundException(componentID);
        }

        return comp;
    }

    public Map<String, Component> getComponents() {
        return components;
    }

    public PartnershipFactory getPartnershipFactory() throws ComponentNotFoundException {
        return (PartnershipFactory) getComponent(PartnershipFactory.COMPID_PARTNERSHIP_FACTORY);
    }

    public MessageFactory getMessageFactory() throws ComponentNotFoundException {
        return (MessageFactory) getComponent(MessageFactory.COMPID_MESSAGE_FACTORY);
    }

    public Processor getProcessor() throws ComponentNotFoundException {
        return (Processor) getComponent(Processor.COMPID_PROCESSOR);
    }

    /**
     * This method is called by the <code>BaseSession</code> constructor to set up any global
     * configuration settings.
     *
     * @throws OpenAS2Exception If an error occurs while initializing systems
     */
    protected void init() throws OpenAS2Exception {
        initJavaMail();
    }

    /**
     * Adds a group of content handlers to the Mailcap <code>CommandMap</code>. These handlers are
     * used by the JavaMail API to encode and decode information of specific mime types.
     *
     * @throws OpenAS2Exception If an error occurs while initializing mime types
     */
    private void initJavaMail() throws OpenAS2Exception {
        MailcapCommandMap mc = (MailcapCommandMap) CommandMap.getDefaultCommandMap();
        mc.addMailcap(AS2Standards.DISPOSITION_TYPE + ";; x-java-content-handler=org.openas2.lib.util.javamail.DispositionDataContentHandler");
        CommandMap.setDefaultCommandMap(mc);
    }

    private void checkPollerModuleConfig(String pollerDir) throws OpenAS2Exception {
        if (polledDirectories.containsKey(pollerDir)) {
            Map<String, Object> meta = polledDirectories.get(pollerDir);
            throw new OpenAS2Exception("Directory already being polled from config in " + meta.get("configSource") + " for the " + meta.get("partnershipName") + " partnership: " + pollerDir);
        }
    }

    private void trackPollerModule(String pollerDir, String partnershipName, String configSource, ProcessorModule pollerInstance) {
        Map<String, Object> meta = new HashMap<String, Object>();
        meta.put("partnershipName", partnershipName);
        meta.put("configSource", configSource);
        meta.put("pollerInstance", pollerInstance);
        polledDirectories.put(pollerDir, meta);
    }

    /**
     * Starts every directory poller that is not already running.
     * <p>
     * A poller that is already running is left alone. Starting one again gives it a second timer, and
     * stopping it only cancels the newest, so the others carry on for as long as the server runs. This
     * is called again after the partnerships are reloaded, when the pollers declared in config.xml are
     * still running, so each reload used to give every one of them another timer.
     * <p>
     * A poller that fails to start is reported without stopping the rest starting.
     *
     * @throws OpenAS2Exception - the first poller that failed to start, once the rest have been started
     */
    public void startPartnershipPollers() throws OpenAS2Exception {
        OpenAS2Exception firstFailure = null;
        for (Map.Entry<String, Map<String, Object>> entry : polledDirectories.entrySet()) {
            Map<String, Object> meta = entry.getValue();
            DirectoryPollingModule poller = (DirectoryPollingModule) meta.get("pollerInstance");
            if (poller.isRunning()) {
                continue;
            }
            LOGGER.trace("Starting directory poller:" + meta);
            try {
                poller.start();
            } catch (OpenAS2Exception e) {
                LOGGER.error("Failed to start the directory poller for " + meta.get("partnershipName") + " polling "
                        + entry.getKey() + ": " + Logging.getExceptionMsg(e), e);
                if (firstFailure == null) {
                    firstFailure = e;
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    /**
     * Reports each directory poller that is not running.
     * <p>
     * The pollers are not processor modules, so the check of the active modules never looked at
     * them, and a server whose pollers had all stopped still passed the health check while sending
     * nothing. Only whether each poller is running is checked: a poller's own check looks at its
     * outbox folder, and doing that for every partnership on every health check would mean a call to
     * the file system per partnership each time, which adds up on a network share.
     * <p>
     * While the partnerships are being reloaded their pollers are replaced, so a check made at that
     * moment can report pollers that are about to start. A probe should allow for a failure or two
     * in a row before acting on it.
     */
    public boolean checkDirectoryPollers(List<String> failures) {
        boolean healthy = true;
        for (Map.Entry<String, Map<String, Object>> entry : polledDirectories.entrySet()) {
            DirectoryPollingModule poller = (DirectoryPollingModule) entry.getValue().get("pollerInstance");
            if (!poller.isRunning()) {
                healthy = false;
                failures.add("The directory poller for " + entry.getValue().get("partnershipName") + " is not running so files in "
                        + entry.getKey() + " are not being sent.");
            }
        }
        return healthy;
    }

    public void destroyPartnershipPollers(String configSourceFilter) {
        LOGGER.trace("Destroying partnership pollers...");
        List<String> stoppedPollerKeys = new ArrayList<String>();
        for (Map.Entry<String, Map<String, Object>> entry : polledDirectories.entrySet()) {
            Map<String, Object> meta = entry.getValue();
            if (configSourceFilter != null && !meta.get("configSource").equals(configSourceFilter)) {
                continue;
            }
            DirectoryPollingModule poller = (DirectoryPollingModule) meta.get("pollerInstance");
            try {
                LOGGER.trace("Destroying poller:" + meta);
                if (poller.isRunning()) {
                        poller.stop();
                        poller = null;
                }
                // track the removed pollers keys to update the map after iteration to avoid concurrent modification error
                stoppedPollerKeys.add(entry.getKey());
            } catch (Exception e) {
                // something went wrong stopping it - report and keep going but make sure the key is still removed
                LOGGER.error("Failed to stop a partnership poller for directory " + entry.getKey() + ": " + meta, e);
                stoppedPollerKeys.add(entry.getKey());
            }
        }
        for (String pollerKey : stoppedPollerKeys) {
            // Remove the poller entry in the map now that we have killed the active poller
            polledDirectories.remove(pollerKey);
            LOGGER.trace("Removed poller from cache map:" + pollerKey);
        }
    }

    /**
     * Synchronously stop and untrack the poller for a single named partnership, if one is
     * currently registered. Used when a partnership is deleted outside of a full config
     * reload (e.g. via the REST API) so that its outbox directory is freed up immediately
     * rather than waiting for the next scheduled partnerships file refresh.
     *
     * @param partnershipName - name attribute value for the partnership whose poller should be destroyed
     */
    public boolean drainWorkInProgress() {
        String value = Properties.getProperty(Properties.SHUTDOWN_WAIT_SECONDS, Properties.DEFAULT_SHUTDOWN_WAIT_SECONDS);
        long seconds;
        try {
            seconds = Math.max(0, Long.parseLong(value.trim()));
        } catch (NumberFormatException e) {
            LOGGER.warn("Invalid " + Properties.SHUTDOWN_WAIT_SECONDS + " value \"" + value + "\", using "
                    + Properties.DEFAULT_SHUTDOWN_WAIT_SECONDS);
            seconds = Long.parseLong(Properties.DEFAULT_SHUTDOWN_WAIT_SECONDS);
        }
        return drainWorkInProgress(TimeUnit.SECONDS.toMillis(seconds));
    }

    public boolean drainWorkInProgress(long timeoutMillis) {
        List<ActiveModule> modules = new ArrayList<ActiveModule>();
        // Directory pollers are tracked here rather than by the processor, so both have to be asked
        for (Map<String, Object> meta : polledDirectories.values()) {
            modules.add((ActiveModule) meta.get("pollerInstance"));
        }
        try {
            modules.addAll(getProcessor().getActiveModules());
        } catch (ComponentNotFoundException e) {
            LOGGER.warn("No processor found to stop modules taking new work: " + e.getMessage());
        }
        // Stop everything taking new work before waiting on any of it, so the waits overlap
        for (ActiveModule module : modules) {
            module.stopTakingWork();
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        List<String> stillBusy = new ArrayList<String>();
        for (ActiveModule module : modules) {
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            try {
                if (!module.awaitIdle(Math.max(0, remaining))) {
                    stillBusy.add(describe(module));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stillBusy.add(describe(module));
                break;
            }
        }
        if (stillBusy.isEmpty()) {
            LOGGER.info("All work in progress finished before shutting down.");
            return true;
        }
        LOGGER.warn("Shutting down with work still in progress after waiting " + timeoutMillis + "ms, which will be"
                + " cut off: " + stillBusy + ". Files part way through being sent are left in the pending folder"
                + " and are reported when the server next starts.");
        return false;
    }

    private String describe(ActiveModule module) {
        if (module instanceof DirectoryPollingModule) {
            return "poller for " + ((DirectoryPollingModule) module).getOutboxDir();
        }
        return module.getClass().getSimpleName();
    }

    public void destroyPartnershipPoller(String partnershipName) {
        String pollerKeyToRemove = null;
        for (Map.Entry<String, Map<String, Object>> entry : polledDirectories.entrySet()) {
            Map<String, Object> meta = entry.getValue();
            if (partnershipName.equals(meta.get("partnershipName"))) {
                DirectoryPollingModule poller = (DirectoryPollingModule) meta.get("pollerInstance");
                try {
                    LOGGER.trace("Destroying poller for deleted partnership " + partnershipName + ":" + meta);
                    if (poller.isRunning()) {
                        poller.stop();
                    }
                } catch (Exception e) {
                    LOGGER.error("Failed to stop the partnership poller for partnership " + partnershipName + ": " + meta, e);
                }
                pollerKeyToRemove = entry.getKey();
                break;
            }
        }
        if (pollerKeyToRemove != null) {
            polledDirectories.remove(pollerKeyToRemove);
            LOGGER.trace("Removed poller from cache map:" + pollerKeyToRemove);
        }
    }

    public DirectoryPollingModule getPartnershipPoller(String partnershipName) {
        for (Map.Entry<String, Map<String, Object>> entry : polledDirectories.entrySet()) {
            Map<String, Object> meta = entry.getValue();
            if (partnershipName.equals(meta.get("partnershipName"))) {
                return (DirectoryPollingModule) meta.get("pollerInstance");
            }
        }
        return null;
    }

    public DirectoryPollingModule getPartnershipPoller(String senderAs2Id, String receiverAs2Id) {
        // search by the defaults since the partnershipName used as the key is not consistent due to config.xml defined pollers issue
        // so iterate over all and search by the AS2 ID's in the defaults element
        for (Map.Entry<String, Map<String, Object>> entry : polledDirectories.entrySet()) {
            Map<String, Object> meta = entry.getValue();
            DirectoryPollingModule pollerModule = (DirectoryPollingModule)meta.get("pollerInstance");
            String defaults = pollerModule.getParameters().get("defaults");
            if (defaults != null && defaults.contains("receiver.as2_id=" + receiverAs2Id) && defaults.contains("sender.as2_id=" + senderAs2Id)) {
                    return pollerModule;
            }
        }
        return null;
    }

    public void loadPartnershipPoller(Node moduleNode, String partnershipName, String configSource) throws OpenAS2Exception {
        DirectoryPollingModule procmod = (DirectoryPollingModule) XMLUtil.getComponent(moduleNode, this);
        if (procmod == null) {
            // Must be disable so do nothing
            return;
        }
        String pollerDir = procmod.getParameters().get(DirectoryPollingModule.PARAM_OUTBOX_DIRECTORY);
        if (pollerDir == null || pollerDir.length() == 0) {
            throw new OpenAS2Exception("Poller is missing outboxdir parameter for partnership: " + partnershipName);
        }
        pollerDir = FileUtil.getNormalisedPath(pollerDir);
        try {
            checkPollerModuleConfig(pollerDir);
        } catch (OpenAS2Exception oae) {
            try {
                procmod.stop();
                procmod = null;
            } catch (Exception e) {
                throw new OpenAS2Exception("Failed to destroy a partnership poller that has config errors", e);
            }
            throw new OpenAS2Exception("Partnership poller cannot be loaded because there is a configuration error: " + partnershipName, oae);
        }
        /*
        Processor proc = (Processor)getComponent(Processor.COMPID_PROCESSOR);
        proc.getModules().add(procmod);
        */
        trackPollerModule(pollerDir, partnershipName, configSource, procmod);
    }

    public String getBaseDirectory() {
        return baseDirectory;
    }

    void setBaseDirectory(String dir) {
        baseDirectory = dir;
        Properties.setProperty(Properties.APP_BASE_DIR_PROP, baseDirectory);
    }

}
