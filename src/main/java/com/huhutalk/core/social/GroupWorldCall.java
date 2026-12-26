package com.huhutalk.core.social;

import com.huhutalk.core.social.GroupDialogueScheduler.Trigger;
import com.huhutalk.core.social.groupdialogue.GroupPaymentService.Stage;
import com.huhutalk.core.social.groupdialogue.GroupProviderTransport.Outcome;
import com.huhutalk.core.social.groupdialogue.GroupProviderTransport.Result;
import java.io.IOException;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;

/** One world allowance receipt per provider operation, independent of sponsor payment. */
final class GroupWorldCall implements SocialModel.DispatchObserver, AutoCloseable {
    private final SocialPolicyStore policy;
    private final SocialPolicyStore.Request receipt;
    private boolean handedOff;

    private GroupWorldCall(SocialPolicyStore policy, SocialPolicyStore.Request receipt) {
        this.policy = policy;
        this.receipt = receipt;
    }

    // A null result denies dispatch. Player conversations keep their normal sponsor authorization.
    static GroupWorldCall reserve(SocialPolicyStore policy, UUID group, UUID turn, UUID operation,
                                  Trigger trigger, Stage stage, SocialPolicyStore.Scope maid) throws IOException {
        if (stage != Stage.SUMMARY && trigger != Trigger.IDLE) return new GroupWorldCall(policy, null);
        long now = System.currentTimeMillis();
        var hold = switch (stage) {
            case REPLY -> policy.reserveGroupModel(maid, SocialPolicyStore.Stage.GROUP_OPENING,
                    group, turn, operation, now);
            case SUMMARY, JUDGMENT -> policy.reserveGroupModel(new SocialPolicyStore.GroupScope(group, null),
                    stage == Stage.SUMMARY ? SocialPolicyStore.Stage.GROUP_SUMMARY
                            : SocialPolicyStore.Stage.GROUP_JUDGMENT, turn, operation, now);
            default -> throw new IllegalArgumentException("Expected group text stage");
        };
        return hold.request() == null ? null : new GroupWorldCall(policy, hold.request());
    }

    @Override public boolean beforeSend(String provider, String model) throws IOException {
        return receipt == null || policy.beginGroupModelDispatch(receipt, System.currentTimeMillis(), provider, model);
    }

    @Override public void response(int status, SocialPolicyStore.Usage usage) throws IOException {
        if (receipt != null) policy.observeGroupModelResponse(receipt, status, usage);
    }

    CompletionStage<Result<String>> track(CompletionStage<Result<String>> sending, Executor server) {
        if (receipt == null) return sending;
        var tracked = sending.handleAsync((result, failure) -> {
            var outcome = failure == null && result != null ? result.outcome() : Outcome.UNKNOWN;
            boolean allowed = policy.canDeliverGroupModel(receipt, System.currentTimeMillis());
            try {
                settle(outcome);
            } catch (IOException e) {
                throw new CompletionException(e);
            }
            if (failure != null) throw new CompletionException(failure);
            return outcome == Outcome.SUCCEEDED && !allowed ? new Result<String>(Outcome.FAILED, null) : result;
        }, server);
        handedOff = true;
        return tracked;
    }

    private void settle(Outcome outcome) throws IOException {
        if (policy.releaseKnownUnsentGroupModel(receipt)) return;
        var status = switch (outcome) {
            case SUCCEEDED -> SocialPolicyStore.Status.SUCCEEDED;
            case FAILED -> SocialPolicyStore.Status.FAILED;
            default -> SocialPolicyStore.Status.UNKNOWN;
        };
        policy.settle(receipt.id(), status, status.name().toLowerCase(Locale.ROOT), null, null);
    }

    @Override public void close() throws IOException {
        if (!handedOff && receipt != null) settle(Outcome.UNKNOWN);
    }
}
