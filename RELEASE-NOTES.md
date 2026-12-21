#              OpenAS2 Server
#              Version 4.16.0
#              RELEASE NOTES
-----
The OpenAS2 project is pleased to announce the release of OpenAS2 4.16.0

The release download file is: OpenAS2Server-4.16.0.zip

The zip file contains a PDF document (OpenAS2HowTo.pdf) providing information on installing and using the application.
## NOTE: Testing covers Java 17 to 26.

Version UNRELEASED
===========================

This is a security enhancement and bugfix release.
1. Fix the REST API refusing valid credentials and failing with a server error on malformed ones. The Basic credentials
   were split on every colon, so a password containing a colon could never log in, and an empty password or a header
   that was not valid Base64 failed the request with a 500 instead of a 401. The scheme in the Authorization header was
   not checked, the user ID and password were compared in a way whose timing depends on how much of them matched, and
   the user ID was logged at INFO on every request. Only the first colon now separates the user ID from the password,
   every malformed or missing header gets a 401, a scheme other than Basic is refused, the comparison takes the same
   time whatever matched, and the user ID is logged at DEBUG. The request is also no longer treated as coming from an
   administrator until its credentials have been checked, and it records the user who sent it. Two things a client
   could get away with before no longer work: the header must start with "Basic " (bare Base64 credentials are
   refused), and the credentials are decoded as UTF-8. A password with characters outside ASCII that is set in
   openas2.properties must be written with \uXXXX escapes, since that file is read as ISO-8859-1.
2. Add an audit log of the REST API. Every request now writes one line to the "OpenAS2.audit" logger with the user who
   made it, how they authenticated, the HTTP method, the resource, action and item it named, and the outcome: OK, ERROR
   (including a command that failed although the request answered 200), UNAUTHENTICATED with the user name a refused
   login offered, or DENIED for a request refused for another reason, such as coming from a browser origin that is not
   allowed. Refusals are logged at WARN, everything else at INFO. Form fields and query values are never logged since
   they can carry passwords and keys, and values taken from the request are escaped so they cannot forge a line or a
   field. The lines go wherever the root logger sends them, at its level, unless AUDIT_LOG_ENABLED is set to true, as a
   Java system property (for example start-openas2.sh -DAUDIT_LOG_ENABLED=true) or as an environment variable, which
   writes them to audit-<date>.txt in the log folder instead. A request that fails with an unexpected error now gets a
   500 with the API's usual JSON error, the details going to the server log, instead of the HTTP server's own error
   page, so that it is audited too.
3. Add permissions to the REST API. Each command now needs a permission on the kind of object it reads or changes:
   cert:read, cert:write, partner:read, partner:write, partnership:read, partnership:write, messages:read or log:write.
   A role is a property such as "restapi.command.processor.role.Operator=partnership:read,partnership:write" naming the
   permissions it grants, and "*" grants all of them. A caller authenticated by a method that carries roles gets the
   permissions of their roles and is refused with a 403, recorded as DENIED in the audit log, when they lack the one a
   command needs. A command with no permission of its own needs "*", so a command added later is only open to an
   administrator until it is given one, and "cert import", which opens a file on the server, needs "*" too. Grant the
   write permissions on partners, partnerships and certificates only to people trusted with the server, since a
   partnership's attributes choose the folders it reads and the URL it sends to. Any authenticated caller can ask for
   the version. A role granting an unknown permission stops the server starting. Nothing changes for an existing
   installation: the userid/password login is the administrator and keeps every permission.
4. Accept OAuth 2.0 bearer tokens from an OpenID Connect provider on the REST API, so each user can sign in with their
   own account (for example in Microsoft Entra ID, Keycloak, Okta or Auth0) and get only the permissions of the roles in
   their token. Set "restapi.command.processor.oidc_enabled=true" with the provider's issuer URL ("oidc_issuer") and the
   audience the tokens are issued for ("oidc_audience"). The provider's signing keys are found through its discovery
   document, or set with "oidc_jwks_uri", and both URLs must use https unless the provider runs on the same machine. A
   token is accepted only if it is a JWT signed with one of the provider's keys by an asymmetric algorithm, issued by
   that issuer for that audience, and within its validity period, allowing "oidc_clock_skew_seconds" (default 60) for
   clock differences. Role names are read from "oidc_roles_claim" (default "roles", where Entra puts app roles): several
   claims can be listed, a dotted path such as "realm_access.roles" reads a nested claim, and only the "scp" and "scope"
   claims are split on spaces. The audit log records the user name from "oidc_username_claim" (default
   "preferred_username") and the unchanging identifier from "oidc_subject_claim" (default "sub"; use "oid" for Entra).
   The keys are cached and fetched again when the provider rotates them. If the provider cannot be reached at startup
   the server still starts, and bearer tokens are refused until it can be. The userid/password login keeps working
   alongside tokens as the administrator and can be turned off with
   "restapi.command.processor.basic_auth_enabled=false". Both switches must be true or false, and anything else stops
   the server starting. This adds the nimbus-jose-jwt library.

Version 4.16.0 2026-12-15
===========================

This is a minor enhancement and bugfix release.
1. Fix a reload of the partnerships file sometimes failing on a partnership that is correct in the file, reporting it as
   "missing a node entry" for its sender or receiver, after which every change made through the API could fail the same
   way until the server was restarted. The reload read the partnerships while API commands were reading them on other
   threads, which the XML document does not support even when every thread only reads it, and it replaced the document
   the commands work on before checking that it had loaded. The reload now waits for any command in progress, and a
   reload that fails leaves the running partnerships, their pollers and the document as they were. The number of
   partners and partnerships loaded is now logged, since the same fault could also load only some of them without
   reporting an error.
2. Fix outbound sending stopping after a partner or partnership is changed through the API when the partnerships are
   stored in the XML file. A change made through the API replaced every partnership directory poller with a new one that
   was never started. Only the reload that followed, once the partnerships file was seen to have changed, started them
   again, so every change paused sending for up to the file check interval, and when that reload failed nothing was sent
   until the server was restarted. The pollers are now started as part of the change, and a partnership added through
   the API starts polling straight away. Starting the pollers also no longer gives a poller that is already running a
   second timer, which each reload of the partnerships file did to the pollers declared in config.xml.
3. Make the health check module report directory pollers that are not running. The pollers are not processor modules, so
   the health check never looked at them, and a server that had stopped picking up files to send still passed it, which
   left a probe using it unable to restart the server. Each poller declared in a partnership or in config.xml is now
   checked, and one that is not running fails the health check with the partnership and the outbox folder it polls. Only
   whether each poller is running is checked, not its outbox folder, so the check does not make a call to the file
   system for every partnership. While the partnerships are being reloaded their pollers are briefly replaced, so a
   probe should allow for a failure or two in a row before restarting the server.
4. Resend after an asynchronous MDN response fails sends the MDN instead of the original document
5. Add the missing MDN_FILE_PATH column to an existing tracking table on start
6. Store error MDN responses and record when an MDN error is not resent.
7. Store the MDN outcome when the "await async MDN" state is tracked after the MDN arrived.
8. Log an orderly stop of the HTTP listeners at DEBUG instead of ERROR level.
9. Log MDN processing errors that were silently droppedi - some exceptions ommitted to log the exception..
10. Change default configuration so it does not expose the H2 tracking database to the network with known administrator credentials.
11. Prevent GET actions from modifying data in the user interface API and provide control of CORS origins..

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
