package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.design.CanonicalCase;

/**
 * One automation channel capable of authoring, validating, executing and repairing an approved
 * case family.
 *
 * <p>A channel is selected only from the approved case {@code protocol/surface}. It must never
 * claim support for a surface it cannot genuinely automate: the desktop Web channel is not native
 * mobile coverage, and a functional API channel is not a performance engine. Routing itself is
 * eligibility only; {@link #author(AuthoringContext)} and any later execution gateway must
 * revalidate the exact current T approval and approved case digest before writing or running
 * anything.</p>
 */
public interface AutomationChannel {

   /** Stable channel id such as {@code rest-api} or {@code web-browser}. */
   String id();

   /**
    * Pure eligibility check based on the approved case definition. It must not perform I/O,
    * authorize writes or substitute a different protocol/surface.
    */
   boolean supports(CanonicalCase testCase);

   /**
    * Declares the channel's protocol, required extension and authoring/validation/execution/
    * evidence/coverage/repair support for the explicitly supplied context.
    */
   ChannelCapabilities capabilities(ChannelContext context);

   /**
    * Authors one approved case. Implementations must check {@link AuthoringContext#approval()},
    * selected case ids, execution policy and approved case digest against the current flow state
    * before any write or execution.
    */
   AuthoringResult author(AuthoringContext context);
}
