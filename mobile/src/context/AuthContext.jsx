import React, { createContext, useContext, useEffect, useState, useCallback } from 'react';
import { AppState } from 'react-native';
import { supabase } from '../lib/supabaseClient';
import { API_BASE, authAPI, leadsAPI, tasksAPI, onDataMutation, notifyDataMutation } from '../services/api';
import {
  syncUpcomingAlarmsFromLeadsAndTasks,
  syncNativeAuthSession,
  clearNativeAuthSession,
  consumeNativePendingActions,
} from '../services/notificationService';

const AuthContext = createContext(null);

export function AuthProvider({ children }) {
  const [session, setSession] = useState(null);
  const [user, setUser] = useState(null);
  const [loading, setLoading] = useState(true);

  const loadUserProfile = useCallback(async (authUser) => {
    if (!authUser) { setUser(null); return; }
    try {
      const data = await authAPI.me();
      setUser(data);
    } catch (err) {
      console.error('[AuthContext] Failed to load profile:', err.message);
      setUser(null);
    }
  }, []);

  useEffect(() => {
    supabase.auth.getSession().then(({ data: { session } }) => {
      setSession(session);
      loadUserProfile(session?.user).finally(() => setLoading(false));
    });

    const { data: { subscription } } = supabase.auth.onAuthStateChange(async (_event, session) => {
      setSession(session);
      if (session) {
        await loadUserProfile(session.user);
      } else {
        setUser(null);
      }
      setLoading(false);
    });

    return () => subscription.unsubscribe();
  }, [loadUserProfile]);

  const signIn = async (email, password) => {
    const { data, error } = await supabase.auth.signInWithPassword({ email, password });
    if (error) throw error;
    return data;
  };

  const signOut = async () => {
    await clearNativeAuthSession();
    await supabase.auth.signOut();
    setUser(null);
    setSession(null);
  };

  // ── Role definitions ───────────────────────────────────────────────────
  const email = (user?.email || '').toLowerCase();
  const role = (user?.role || '').toLowerCase();
  const FOUNDER_EMAILS = ['vinaykarir@ghar.in', 'asif@ghar.in', 'sourav@ghar.in'];

  const isSuperAdmin = role === 'super_admin' || role === 'superadmin' || user?.is_super_admin === true || FOUNDER_EMAILS.includes(email);
  const isAdmin = isSuperAdmin || role === 'admin';
  const isManager = role === 'manager';
  const isExecutive = role === 'executive';

  const canDownloadExcel = isSuperAdmin;
  const canCreateUsers = isSuperAdmin || isAdmin;
  const canManageTeam = isSuperAdmin || isAdmin || isManager;
  const canViewAllLeads = isSuperAdmin || isAdmin || isManager;

  // ── Assignment stats ───────────────────────────────────────────────────
  const [assignedStats, setAssignedStats] = useState({
    assignedToMeCount: 0,
    unreadAssignmentNotifs: 0,
    newAssignedCount: 0,
    unassignedCount: 0,
    hasPendingAlert: false,
    teamMembers: [],
  });

  const refreshAssignedStats = useCallback(async () => {
    if (!session?.user) return;
    try {
      const data = await leadsAPI.getAssignedStats();
      if (data) setAssignedStats(data);
    } catch {}
  }, [session]);

  const syncAlarmsFromBackend = useCallback(async () => {
    if (!session?.user) return;
    if (session?.access_token) {
      await syncNativeAuthSession(API_BASE, session.access_token, session.user.id);
    }
    const actions = await consumeNativePendingActions(leadsAPI, tasksAPI).catch(() => []);
    if (actions?.length) {
      notifyDataMutation({ source: 'native_alarm', timestamp: Date.now() });
    }
    try {
      const [leadsRes, tasksRes] = await Promise.all([
        leadsAPI.list({ limit: 50 }).catch(() => null),
        tasksAPI.list().catch(() => null),
      ]);
      const leads = leadsRes?.leads || leadsRes?.data || (Array.isArray(leadsRes) ? leadsRes : []);
      const tasks = tasksRes?.tasks || tasksRes?.data || (Array.isArray(tasksRes) ? tasksRes : []);
      await syncUpcomingAlarmsFromLeadsAndTasks(leads, tasks);
    } catch {}
  }, [session]);

  useEffect(() => {
    if (session?.user) {
      refreshAssignedStats();
      syncAlarmsFromBackend();

      const interval = setInterval(refreshAssignedStats, 30000);
      const unsub = onDataMutation(() => {
        refreshAssignedStats();
      });

      const appSub = AppState.addEventListener('change', (state) => {
        if (state === 'active') {
          refreshAssignedStats();
          syncAlarmsFromBackend();
        }
      });

      return () => {
        clearInterval(interval);
        unsub?.();
        appSub.remove();
      };
    }
  }, [session, refreshAssignedStats, syncAlarmsFromBackend]);

  return (
    <AuthContext.Provider value={{
      session, user, loading,
      signIn, signOut,
      isSuperAdmin, isAdmin, isManager, isExecutive,
      canDownloadExcel, canCreateUsers, canManageTeam, canViewAllLeads,
      assignedStats, refreshAssignedStats,
      refreshProfile: () => loadUserProfile(session?.user),
    }}>
      {children}
    </AuthContext.Provider>
  );
}

export const useAuth = () => {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used within AuthProvider');
  return ctx;
};
