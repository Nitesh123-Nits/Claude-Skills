package com.example.sip;

import java.time.LocalDate;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class SipJob {

    private final SipPlanRepository plans;
    private final MandateClient mandateClient;
    private final OrderRepository orders;

    public SipJob(SipPlanRepository plans, MandateClient mandateClient, OrderRepository orders) {
        this.plans = plans;
        this.mandateClient = mandateClient;
        this.orders = orders;
    }

    @Scheduled(cron = "0 0 6 * * *")
    public void run() {
        List<SipPlan> due = plans.findByActiveTrueAndNextDateLessThanEqual(LocalDate.now());
        for (SipPlan plan : due) {
            try {
                DebitResult result = mandateClient.debit(plan.getMandateId(), plan.getAmount());
                if (result.isSuccess()) {
                    orders.save(Order.success(plan.getUserId(), plan.getSchemeCode(), plan.getAmount()));
                }
            } catch (Exception e) {
                mandateClient.debit(plan.getMandateId(), plan.getAmount());
            }
            plan.setNextDate(plan.getNextDate().plusMonths(1));
            plans.save(plan);
        }
    }
}
