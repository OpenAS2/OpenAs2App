#              OpenAS2 Server
#              Version 4.15.0
#              RELEASE NOTES
-----
The OpenAS2 project is pleased to announce the release of OpenAS2 4.15.0

The release download file is: OpenAS2Server-4.15.0.zip

The zip file contains a PDF document (OpenAS2HowTo.pdf) providing information on installing and using the application.
## NOTE: Testing covers Java 17 to 25.

Version UNRELEASED
===========================

This is a bugfix release.
1. Fix a reload of the partnerships file sometimes failing on a partnership that is correct in the file, reporting it as
   "missing a node entry" for its sender or receiver, after which every change made through the API could fail the same
   way until the server was restarted. The reload read the partnerships while API commands were reading them on other
   threads, which the XML document does not support even when every thread only reads it, and it replaced the document
   the commands work on before checking that it had loaded. The reload now waits for any command in progress, and a
   reload that fails leaves the running partnerships, their pollers and the document as they were. The number of
   partners and partnerships loaded is now logged, since the same fault could also load only some of them without
   reporting an error.

Version 4.15.0 2026-11-05
===========================

This is a minor enhancement and bugfix release.
1. Fix the AS2 sender's "readtimeout" having no effect, and allow the send timeouts to be set per partnership. When
   "sockettimeout" replaced "readtimeout" as the setting for how long to wait for a partner's response, the shipped
   config.xml and the HowTo kept setting "readtimeout", which was then read and never applied, so sends always timed out
   after 60 seconds whatever it said. "readtimeout" is honoured again as the socket timeout when "sockettimeout" is not
   set. A partnership can also set its own "connecttimeout" and "sockettimeout" attributes, in milliseconds, so a slow
   partner can be given longer without raising the timeout for every partner. Note that a "readtimeout" set in
   openas2.properties now takes effect: the sample file sets module.AS2SenderModule.readtimeout=3000000, 50 minutes, so
   check the value if your properties file was copied from it.
2. Fix the Docker image failing to build, and run OpenAS2 in it as an unprivileged user instead of root (issue #367).
   The image built on Java 11 but the project compiles for Java 17, so "docker build" failed with "invalid target
   release: 17". Both stages now use Java 21. The server now runs as the user "openas2" (UID 1000, group 0), since it
   is usually exposed to the internet. Volumes mounted for the config and data folders must be writable by that user:
   see the upgrade notes in RELEASE-NOTES.md and the README.
3. Fix message tracking records being left with an out of date state under load (issue #517). Each tracking event was
   written to the database on a new thread of its own, and threads do not run in the order they are started, so when
   several messages were being processed a message's events could be written out of order and an earlier state such as
   "sending started" overwrite a later one such as "MDN received", leaving a delivered message recorded as still being
   sent. The events are now written in order on one thread per tracking module, still without processing waiting on
   the database, and shutting down waits for the events already queued so the record of what was just sent is not lost.

Version 4.14.0 2026-10-13
===========================

This is a minor enhancement and bugfix release.
1. Fix enabling the SSL trust keystore stopping every other HTTPS partner being trusted. The keystore replaced the
   certificates the JVM trusts instead of adding to them, so trusting one partner through it stopped every partner with a
   publicly issued certificate being trusted unless their root was imported into it as well. When an SSL trust keystore is
   defined, a server is now trusted if either the keystore or the JVM trust store trusts it, with nothing further to
   configure. This is also how to connect to a partner whose HTTPS server presents only its own certificate without the
   intermediate that issued it, which fails with "PKIX path building failed": import the intermediate into the SSL trust
   keystore, which is reloaded without a restart.
2. Fix shutting down cutting off files part way through being sent, which is what happens on every restart of a container
   or service. The shutdown hook only stopped the modules held by the processor, and the directory pollers are not among
   them, so they were never stopped, and nothing waited for a send in progress: the process exited underneath it. The
   file was left in the pending folder, never sent and never moved to the error folder if the transmission had not
   started, and possibly received by the partner if it had. Shutting down, whether from a termination signal or the
   "shutdown" command, now stops the pollers and the resender picking up new files, waits for the files already being
   sent, and leaves files not yet started in the outbox to be sent after the restart. The wait is limited overall by the
   new "shutdown_wait_seconds" property, 25 by default to stay inside the 30 seconds Kubernetes allows before killing the
   process. When the server starts it also logs a warning for each file an earlier, cut off send left in the pending
   folder, saying whether it was never transmitted and can be moved back to its outbox, or may have reached the partner
   and should be checked before being sent again.
3. Normalise poller directory paths iwhen loading to better ensure there is only one poller per directory.


## Upgrade Notes
 See the openAS2HowTo appendix for the general process on upgrading OpenAS2.

 Below are some specific things to focus on depending on which version you are upgrading from.

 **You must review all notes for the relevant intermediate versions from your version to this release version.**

### Upgrading to a version after 4.14.0 if you run the OpenAS2 Docker image:
      1. The image now runs OpenAS2 as the unprivileged user "openas2" (UID 1000, group 0) instead of root. Volumes
         mounted for /opt/openas2/config and /opt/openas2/data must be writable by that user or the server will fail to
         start with "Permission denied". Change their ownership (for example "chown -R 1000:0 ./config ./data"), set
         fsGroup in a Kubernetes pod securityContext, or keep running as root with "docker run --user 0" while the
         volumes are migrated. See the README for details.

### Upgrading to 4.6.1 or newer from any older version if using parallel processing mode:
      1. Ensure you change the property for enabling parallel mode by removing the 3rd consecutive "l" from "process_files_in_paralllel".

### Upgrading to 4.0 or newer from any older version:
      1. Ensure you implement all logging that you had configured for earlier versions using the logback configuration or replace with another framework that works with SLF4J facade. See the OpenAS2HowTo.pdf logging section for more details.
      2. The property for email configuration in the config.xml changed:
          Change ALL occurrences of javax.mail.properties to jakarta.mail.properties in config.xml and the .properties file if you implemented it.
      3. If using an external database for message state tracking, make sure that your configuration will work with the new Hikari JDBC pool that improves performance. See the OpenAS2HowTo.pdf message state tracking section for more details.
      4. Completely replace all library files in the existing "lib" folder with the ones supplied in the new install package (per recommended standard procedure in the user guide).

### Upgrading to 3.6 or newer from 3.5 (or older) version:
      1. Run the following command after the upgrade of the code base is complete and BEFORE you start the OpenAS2 server:
          - Open a shell (Command prompt or Powershell in Windows or a Terminal window in NIX systems)
          - Run this command (NOTE the backslash escape to prevent command line expansion of asterisk):
              > java -cp /path/to/openas2/lib/\* <version of DB before upgrade> <DB user> <DB password> <path to DB file excluding the .mv.db extension>
            The version of the DB before upgrade will be the same last 3 digits of the h2 jar file in your install BEFORE the upgrade.
            If upgrading from 3.5.0 then the number is 214.
            The user ID, password and location of the DB file will be in your config file or if overridden then in the custom properties file.
            As an example assuming a vanilla install of OpenAS2 in /opt/OpenAS2 folder (replace / with \ for Windows):
              > cd /opt/OpenAS2
              > java -cp lib/\* UpgradeH2Database 214 sa OpenAS2 config/DB/openas2
 
### Upgrading to 3.xx from 2.x (or older) version:
## NOTE: The old config will work without change but it is strongly recommended that you follow these steps to convert your existing configuration to the new format as it provides a cleaner and less complicated setup and the old config will eventually be discontinued
      1. Follow the instructions for specific versions between your current version and this version as defined below before executing the commands below to convert your existing config.xml and partnerships.xml files to use the enhanced poller configuration.
      2. Open a terminal window (command window in Windows)
      3. Change to the <install>/config directory of the new version.
      4. Copy the config.xml and partnerships.xml from your existing version to the new version if not already done in other steps.
      5. Run this command: java -cp ../lib/\* org.openas2.upgrades.MigratePollingModuleConfig config.xml partnerships.xml
      6. A backup will be created of the original file (with .00 extension|) that can be removed if the conversion is successful.

### If upgrading from versions older than 2.12.0:
      1. If you are using the DB tracking module with the default H2 database then you will need to follow the DB upgrade steps "Appendix: Updating database structure" defined in the OpenAS2HowTo.pdf to ensure you do not lose your existing data because the new H2 version has issues with old databases.
      2. A change to the way the private key is looked up in the receiver handler means that if you have duplicated a certificate in the keystore, some partnerships may start to fail. This fix may fix other strange certificate issues when receiving messages. To fix partnership failures that occur after the upgrade, find the duplicates and remove them making sure the one you leave behind is the one with the correct private key. Alternatively, use the **use_new_certificate_lookup_mode** attribute at partnership level set to **false** and the old mechanism will be used but this is not advised as a long term solution as it will eventually be removed in a future version.


### If you have been passing the password for the certificate file on the command line in a shell script (no change to the Windows .bat file):
      1. The mechanism to pass the password on the command line has changes. You must now use this format:
          -./start_openas2.sh -Dorg.openas2.cert.Password=<keyStorePwd>
          where <keyStorePwd> is either a reference to an environment variable or  the actual paasword itself.
          Since passing the password in the command line does not provide for any additional security, it is recommended you use the new environment variable option described in the docs.

### If upgrading from versions older than 2.9.4:
      1. There is a script in the "upgrade" folder : <installDir>/bin/upgrade/config_transform.sh.
         This script can be run without parameters to get usage message.
         The simplest way to run it is to open a terminal in the upgrade folder and run:
            config_transform.sh <path to old config.xml file>
          This will produce a file named config.xml.new in the upgrade folder. Copy this file to the config.xml in the new OpenAS2 version.
          Windows user can use the new Linux shell to run the above script or run this command from within the upgrade folder:
         java -jar lib/saxon9he.jar -xsl:config.xslt  -o:config.xml.new -s:<path to old config.xml file>

### If upgrading from versions older than 2.9.0:
      1. Run the schema upgrade process as defined in the Appendix for the relevant database you are tracking messages in.

### If upgrading from versions older than 2.5.0:
      1. Change the name of the MDN sender module from "AsynchMDNSenderModule" to "MDNSenderModule" in the config.xml if using your existing config.xml file in the upgrade. If "AsynchMDNSenderModule" is not in the config then add the following: <module classname="org.openas2.processor.sender.MDNSenderModule" retries="3"/>
      2. Change the name of the partnership attribute "messageid" to "as2_message_id_format" if used in any partnership definition.
      3. Change the "as2_mdn_options" attribute to use $attribute.sign$ instead of hard coded signing algorithm
      4. If you experience issues with partners failing that were working in the previous version, check the troubleshooting section of the OpenAS2HowTo guide - specifically the issues around Content Transfer Encoding and Content Length/Chunking


### If upgrading from versions older than 2.4.1:
      1. If you have developed custom modules to enhance OpenAS2 they will need to be upgraded to include a healthcheck() method.
### If upgrading from versions older than 2.3.0:
      1. If using a custom startup script, re-integrate your customizations into the new script as the jar file for OpenAS2 is now tagged with its release version. (use asterisk [*] in classpath)
### If upgrading from versions older than 2.1.0:
      1. Add the new module to your existing config.xml (see classname="org.openas2.processor.msgtracking.DbTrackingModule" in release config.xml)
      2. If using a custom startup script, re-integrate your customizations into the new script
      3. As of 2.3.1 the log date format was changed to international standard. If you have log processing utilities that rely on a specific date format then you must change as needed (see documentation for mechanism)
  
Java 1.7 or later is required.

## NOTE FOR JAVA 1.5: No longer supported. Use a version prior to 2.2.0 to run on Java 1.5

## NOTE FOR JAVA 1.6: No longer supported as of version 2.5.0. For older versions of OpenAS2 see below
	The version of H2 database included in this release used for storing tracking messages will only support Java 1.7.
	If you do not need the DB tracking feature then simply remove it from the config.xml file.
	Otherwise:
		- download the older version of H2 that was compiled with support for Java 1.6 from this site:
			https://storage.googleapis.com/google-code-archive-downloads/v2/code.google.com/h2database/h2-2014-01-18.zip
		- Extract the file named h2-1.3.175.jar from the zip and replace the h2-1.4.192.jar in the "lib" folder with this one.
		- Change the startup script to include the replaced version of H2 jar in the classpath
		- Start OpenAS2 (required to run next statement successfully) and import the DDL (located in the config folder as db_ddl.sql) into the DB created by the older version like this:
			java -cp [path to OpenAS2 install]/lib/h2-1.3.175.jar org.h2.tools.RunScript -user sa -password OpenAS2 -url jdbc:h2:tcp://localhost:9092/openas2 -script [path to OpenAS2 install]/config/db_ddl.sql

## Historical list of changes: see the changes.txt file in the release package
