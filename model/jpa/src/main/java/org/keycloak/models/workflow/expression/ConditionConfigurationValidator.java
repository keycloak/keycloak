package org.keycloak.models.workflow.expression;

import org.keycloak.models.KeycloakSession;
import org.keycloak.models.workflow.WorkflowConditionProvider;
import org.keycloak.models.workflow.Workflows;

/**
 * Visitor that validates condition configurations at workflow save-time by calling the provider's validate() method.
 * This ensures that configuration errors (e.g., malformed attribute condition parameters) are caught immediately
 * during workflow creation/update, rather than at evaluation time.
 */
public class ConditionConfigurationValidator extends BooleanConditionParserBaseVisitor<Void> {

    private final KeycloakSession session;

    public ConditionConfigurationValidator(KeycloakSession session) {
        this.session = session;
    }

    @Override
    public Void visitEvaluator(BooleanConditionParser.EvaluatorContext ctx) {
        return visit(ctx.expression());
    }

    @Override
    public Void visitExpression(BooleanConditionParser.ExpressionContext ctx) {
        if (ctx.expression() != null) {
            visit(ctx.expression());
        }
        return visit(ctx.andExpression());
    }

    @Override
    public Void visitAndExpression(BooleanConditionParser.AndExpressionContext ctx) {
        if (ctx.andExpression() != null) {
            visit(ctx.andExpression());
        }
        return visit(ctx.notExpression());
    }

    @Override
    public Void visitNotExpression(BooleanConditionParser.NotExpressionContext ctx) {
        if (ctx.notExpression() != null) {
            return visit(ctx.notExpression());
        }
        return visit(ctx.atom());
    }

    @Override
    public Void visitAtom(BooleanConditionParser.AtomContext atom) {
        if (atom.conditionCall() != null) {
            return visit(atom.conditionCall());
        }
        return visit(atom.expression());
    }

    @Override
    public Void visitConditionCall(BooleanConditionParser.ConditionCallContext ctx) {
        String conditionName = ctx.Identifier().getText().replace("_", "-").toLowerCase();
        String parameter = ConditionParserUtil.extractParameter(ctx.parameter());

        // Instantiate the condition provider and call its validate() method
        WorkflowConditionProvider provider = Workflows.getConditionProvider(session, conditionName, parameter);
        provider.validate();

        return null;
    }
}
