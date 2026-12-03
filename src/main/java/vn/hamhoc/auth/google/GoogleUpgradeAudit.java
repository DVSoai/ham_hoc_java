package vn.hamhoc.auth.google;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.hamhoc.auth.service.impl.GoogleAuthService.GoogleGuestUpgraded;

@Component
class GoogleUpgradeAudit {

    private static final Logger LOG = LoggerFactory.getLogger(GoogleUpgradeAudit.class);

    @TransactionalEventListener
    public void recordUpgrade(GoogleGuestUpgraded event) {
        LOG.atInfo().addKeyValue("action", "upgrade_guest").addKeyValue("user_id", event.userId())
                .addKeyValue("provider", "google").log("upgrade_guest user_id={} provider=google", event.userId());
    }
}
